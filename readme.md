# CloudEvaluacion - Backend BFF & Kafka Ecosystem (Spring Boot + Node.js)

Backend BFF (Backend For Frontend) y ecosistema de mensajería del sistema CloudEvaluacion para la asignatura DSY1107 Desarrollo Cloud Native. Expone una API REST protegida con AWS Cognito (IDaaS), actúa como productor de eventos hacia AWS SNS para operaciones CRUD y hacia Apache Kafka para el flujo transaccional de pagos. Además, orquesta un ecosistema de consumidores Node.js que persisten datos en DynamoDB y disparan procesos asíncronos hacia Supabase mediante SNS/Lambda.

> **Nota:** Este repositorio contiene el BFF (Spring Boot), la infraestructura Kafka y los consumidores Node.js. El frontend se documenta en `CloudFrontend`. Las Lambdas y colas SQS se documentan en `CloudLambda`.

---

## 1. Contexto y Alcance (40% IA y Contexto)

### 1.1 Levantamiento del Problema

Los sistemas de gestión académica y pasarelas de pago requieren manejar picos de alta concurrencia sin bloquear al usuario. Un enfoque monolítico síncrono para procesar pagos degrada la experiencia de usuario y expone el sistema a fallos en cascada. CloudEvaluacion resuelve esto implementando una arquitectura orientada a eventos (EDA). Las operaciones de escritura y el procesamiento de pagos se delegan a colas (SNS/SQS y Kafka), permitiendo que el BFF responda inmediatamente mientras los consumidores procesan la lógica de negocio de forma asíncrona y resiliente.

### 1.2 Requerimientos Funcionales (RF)

| Código | Requerimiento |
| :--- | :--- |
| **RF1** | Autenticación delegada a AWS Cognito (JWT) con roles `ADMIN`, `TEACHER`, `STUDENT`. |
| **RF2** | El BFF debe permitir crear cursos, asignar docentes y actualizar precios. |
| **RF3** | El BFF debe permitir a los estudiantes iniciar el pago de un curso, publicando un evento en Kafka. |
| **RF4** | El sistema debe contar con un consumidor de Kafka que procese el pago y actualice su estado en DynamoDB. |
| **RF5** | El sistema debe notificar vía webhook externo (Linode) y auditar en DynamoDB los pagos exitosos. |
| **RF6** | El BFF debe permitir consultar el estado de un pago específico para polling del frontend y el historial de pagos. |
| **RF7** | Las operaciones CRUD deben seguir usando el flujo asíncrono SNS → SQS → Lambda → Supabase. |

### 1.3 Requerimientos No Funcionales (RNF)

| Código | Requerimiento |
| :--- | :--- |
| **RNF1** | El endpoint de inicio de pago (`/pay`) debe responder rápidamente, delegando el procesamiento bancario a Kafka. |
| **RNF2** | Los consumidores de Kafka deben ser idempotentes para evitar duplicar notificaciones o registros de auditoría. |
| **RNF3** | El BFF no gestiona login; solo valida JWT y el header `X-Secret-Gateway`. |
| **RNF4** | Los consumidores Node.js deben implementar reintentos de conexión a Kafka y manejo de errores. |

### 1.4 Historias de Usuario / Casos de Uso

- **US1 (Estudiante):** Como estudiante, quiero comprar un curso y ver un mensaje de “Procesando pago” que se actualice automáticamente a “Completado” sin recargar la página.
- **US2 (Admin):** Como administrador, quiero ver una tabla con todos los pagos en tiempo real desde DynamoDB para auditar las ventas.
- **US3 (Sistema):** Como sistema, necesito que si un pago es exitoso, se dispare automáticamente la inscripción del alumno vía SNS y se notifique a un canal externo.

### 1.5 Tipos de Roles y Alcance

| Rol | Alcance en el Backend (BFF) |
| :--- | :--- |
| **ADMIN** | CRUD de cursos (SNS), edición de precios (SNS), listado global de pagos (DynamoDB). |
| **TEACHER** | Ver sus cursos (Lambda), inscribir alumnos (SNS), crear tareas (SNS). |
| **STUDENT** | Iniciar pago (Kafka), consultar estado de pago (DynamoDB), historial de pagos (DynamoDB), ver tareas (Lambda). |

> **Importante:** Verificar que los nombres de grupos en Cognito coincidan exactamente con los usados por `CognitoJwtAuthenticationConverter` y `@PreAuthorize` (mayúsculas/minúsculas), ya que el código actual usa variantes como `hasRole('Student')`, `hasRole('Admin')` y roles `ADMIN`/`TEACHER`/`STUDENT` en otros controladores.

### 1.6 Flujos de la Aplicación

- **Flujo de Inicio de Sesión:**
  React → Cognito Hosted UI → JWT → API Gateway → BFF (validación de firma y roles).

- **Flujo de Escritura CRUD (SNS):**
  BFF → SNS → SQS → Lambda → Supabase. El BFF responde `202 Accepted`.

- **Flujo de Compra (Kafka - EP3):**
  1. Frontend → `POST /api/student/courses/{id}/pay` → BFF.
  2. BFF publica en Kafka (`payment.initiated`) y responde `200 OK` con estado `pending`.
  3. `consumer-payments`: guarda en DynamoDB (`pending`), simula pasarela, publica en SNS (`STUDENT_ENROLL`) y actualiza a `completed` en DynamoDB.
  4. `consumer-notifications`: lee de Kafka, envía webhook externo y audita en DynamoDB.
  5. `consumer-analytics`: lee de Kafka y guarda métricas en DynamoDB.
  6. Frontend hace polling a `GET /api/student/payments/{id}` hasta ver `completed` o `failed`.

---

## 2. Arquitectura y Diagramas C4

### 2.1 Diagrama C2 (Contexto del Sistema)

> C2 solo en el repositorio de la API, según la pauta.

```text
+--------------+    HTTPS     +--------------+    HTTP     +------------------+
|  React SPA   |------------->| AWS API      |------------>|  EC2 (Docker)    |
|  (Vercel)    |  Bearer JWT  | Gateway      |  X-Secret   |  +------------+  |
|              |<-------------| (HTTP API)   |  Gateway    |  | Spring Boot|  |
+--------------+              +--------------+             |  | BFF        |  |
       |                                                     |  +-----+------+  |
       |  Auth Code                                          +--------+--------+
       v                                                              |
+--------------+                                                      | (Productor Kafka)
| AWS Cognito  |                                                      v
| (User Pool)  |                                           +------------------+
+--------------+                                           |    Apache Kafka  |
                                                           |  (EC2 / KRaft)   |
                                                           | Topic: payment.* |
                                                           +--------+---------+
                                                                    |
                              +-------------------------------------+-------------------------------------+
                              |                                     |                                     |
                              v                                     v                                     v
                    +------------------+                  +------------------+                  +------------------+
                    | Node.js Consumer |                  | Node.js Consumer |                  | Node.js Consumer |
                    | (Payments)       |                  | (Notifications)  |                  | (Analytics)      |
                    +--------+---------+                  +--------+---------+                  +--------+---------+
                             |                                     |                                     |
                             | (SNS)                               | (HTTP Webhook)                      | (DynamoDB)
                             v                                     v                                     v
                    +------------------+                  +------------------+                  +------------------+
                    | AWS SNS -> SQS   |                  | Linode API       |                  | DynamoDB         |
                    | -> Lambda        |                  | (Notificación)   |                  | (AnalyticsTable) |
                    +--------+---------+                  +------------------+                  +------------------+
                             |
                             v
                    +------------------+
                    | Supabase (SQL)   | <--- (Inscripción asíncrona)
                    +------------------+
```

```text
// DynamoDB también recibe escrituras de consumer-payments (PaymentsTable)
// y consumer-notifications (NotificacionesTable).
```

El BFF (EC2) es el núcleo transaccional. El frontend se conecta vía API Gateway. Las operaciones de lectura van a Lambda (síncrono). Las escrituras CRUD van a SNS (asíncrono). Las compras van a Kafka. Los consumidores Node.js leen los eventos, actualizan DynamoDB y, en el caso del consumidor de pagos, emiten un evento SNS para que Lambda realice la inscripción final en Supabase.

### 2.2 Diagrama C3 (Componentes del BFF y Kafka)

**BFF Spring Boot:**
- **Capa API (Controller):** `AdminCourseController`, `TeacherCourseController`, `StudentController`, `PaymentController`.
- **Capa de Integración (Clients):** `AwsLambdaClient` (invocación síncrona), `AwsSnsClient` (publicación de eventos CRUD), `KafkaTemplate` (publicación de pagos).
- **Capa de Seguridad:** `SecretGatewayFilter`, `BearerTokenAuthenticationFilter`, `CognitoJwtAuthenticationConverter`.
- **Capa de Datos (solo lectura para BFF):** `DynamoDbClient` usado en `PaymentController` para leer el estado de los pagos.
- **Configuración Kafka:** `KafkaProducerConfig` (idempotencia, `acks=all`), `KafkaTopicConfig` (tópico `payment.initiated`).

**Ecosistema Kafka Node.js:**

| Servicio | Grupo Kafka | Responsabilidad |
| :--- | :--- | :--- |
| `consumer-payments` | `payments` | Procesa el pago, actualiza DynamoDB y dispara SNS. |
| `consumer-notifications` | `NotificacionesTable` / `notificaciones` | Envía webhook y audita en DynamoDB. |
| `consumer-analytics` | `analytics` | Guarda métricas en DynamoDB. |

---

## 3. Patrón Asíncrono: SNS/SQS y Kafka (EP3)

El BFF implementa un modelo híbrido de mensajería.

### 3.1 Flujo CRUD (SNS → SQS → Lambda)

Utilizado para operaciones administrativas y docentes.
- **Respuesta:** `202 Accepted`.
- **Tópico SNS:** `CloudStudyEvents`.
- **Colas:** `DbWriteQueue`, `NotificationQueue`.
- **Contrato de evento:**

```json
{
  "action": "ADMIN_CREATE_COURSE",
  "data": { "...": "..." }
}
```

El atributo `action` se envía como `MessageAttribute` para aplicar *Filter Policy* en SQS.

### 3.2 Flujo de Pagos (Kafka → Consumidores Node.js → DynamoDB)

Utilizado para el flujo transaccional de compra de cursos.
- **Tópico Kafka:** `payment.initiated` (configurado con 3 particiones en `KafkaTopicConfig`).
- **Productor:** `PaymentController` en Spring Boot (`KafkaTemplate`).
- **Evento publicado:**

```json
{
  "paymentId": "uuid",
  "courseId": 1,
  "courseName": "Desarrollo Cloud Native",
  "studentId": "alumno@duoc.cl",
  "amount": 10000,
  "createdAt": "2026-01-01T00:00:00Z"
}
```

**Consumidores Node.js con grupos distintos:**

| Consumidor | Grupo | Lógica |
| :--- | :--- | :--- |
| `consumer-payments` | `payments` | Crea registro `pending` en `PaymentsTable`, simula retraso bancario, publica en SNS (`STUDENT_ENROLL`) y actualiza a `completed`. |
| `consumer-notifications` | `NotificacionesTable` | Envía HTTP POST a webhook externo (Linode) y guarda auditoría idempotente en `NotificacionesTable`. |
| `consumer-analytics` | `analytics` | Guarda métrica del evento en `AnalyticsTable`. |

---

## 4. Stack Tecnológico

| Componente / Tecnología | Versión / Detalle |
| :--- | :--- |
| **Java** | 21 |
| **Spring Boot** | 4.1.1 |
| **Spring Security** | 7.x |
| **Spring Kafka** | Incluido en Spring Boot |
| **Apache Kafka** | 3.7.0 (imagen oficial, KRaft) |
| **Node.js** | 20+ (consumidores) |
| **AWS SDK for Java v2** | `lambda`, `sns`, `dynamodb` |
| **AWS SDK for JS v3** | `client-dynamodb`, `client-sns` |
| **Docker / Docker Compose** | Última estable |
| **DynamoDB** | Tablas: `PaymentsTable`, `NotificacionesTable`, `AnalyticsTable` |
| **Supabase** | PostgreSQL (usado por Lambda) |
| **Gradle** | Wrapper incluido |

**Dependencias clave del BFF:**
- `spring-boot-starter-security`
- `spring-boot-starter-security-oauth2-resource-server`
- `spring-boot-starter-webmvc`
- `spring-kafka`
- `software.amazon.awssdk:lambda`
- `software.amazon.awssdk:sns`
- `software.amazon.awssdk:dynamodb`
- `tools.jackson:jackson-databind`
- `org.projectlombok:lombok`

---

## 5. Estructura del Proyecto

```text
/
├── bff/                          # Código Spring Boot (BFF)
│   └── src/main/java/alumno/gaboemi/cloudevaluacion/
│       ├── client/               # AwsLambdaClient, AwsSnsClient
│       ├── config/               # SecurityConfig, SecretGatewayFilter,
│       │                         # KafkaProducerConfig, KafkaTopicConfig
│       ├── controller/           # Admin, Teacher, Student, PaymentController
│       ├── dto/                  # PaymentResponse, UpdateCoursePriceRequest, etc.
│       └── security/             # CognitoJwtAuthenticationConverter
│
├── kafka/                        # Consumidores Node.js (EP3)
│   ├── consumer-payments/        # server.js, index.js, kafka-consumer.js
│   ├── consumer-notifications/   # server.js, index.js, kafka-consumer.js
│   └── consumer-analytics/       # server.js, index.js, kafka-consumer.js
│
├── docker-compose.yml            # Kafka, Kafka UI, BFF y consumidores
└── .env                          # Variables de entorno
```

---

## 6. Configuración y Ejecución Local

### 6.1 Requisitos Previos

- JDK 21
- Docker y Docker Compose
- Cuenta AWS con:
  - User Pool de Cognito
  - Topic SNS (`CloudStudyEvents`)
  - Tablas DynamoDB (`PaymentsTable`, `NotificacionesTable`, `AnalyticsTable`)
  - Funciones Lambda desplegadas
- Credenciales AWS para que el BFF y los consumidores interactúen con SNS y DynamoDB.

### 6.2 Variables de Entorno

Crea un archivo `.env` en la raíz:

```env
# Kafka / EC2
EC2_PRIVATE_IP=127.0.0.1

# BFF
PUBLIC_HOST_URL=http://localhost:80
API_GATEWAY_SECRET=secreto_local
COGNITO_ISSUER_URI=[https://cognito-idp.us-east-1.amazonaws.com/us-east-1_XXXXX](https://cognito-idp.us-east-1.amazonaws.com/us-east-1_XXXXX)

# AWS
AWS_REGION=us-east-1
AWS_ACCESS_KEY_ID=tu_access_key
AWS_SECRET_ACCESS_KEY=tu_secret_key
AWS_SESSION_TOKEN=tu_session_token

# SNS
SNS_TOPIC_ARN=arn:aws:sns:us-east-1:123456789012:CloudStudyEvents

# Notificaciones externas
NOTIFICATION_API_KEY=tu_api_key_linode
```

### 6.3 Levantar el Ecosistema

```bash
docker-compose up -d
```

**Servicios levantados:**

| Servicio | Puerto | Descripción |
| :--- | :--- | :--- |
| `kafka` | `29092` externo / `9092` interno | Broker Kafka KRaft. |
| `kafka-ui` | `8084` | UI para inspeccionar tópicos y mensajes. |
| `cloud-evaluacion` | `80` | BFF Spring Boot. |
| `consumer-payments` | interno | Consumidor de pagos. |
| `consumer-notifications` | interno | Consumidor de notificaciones. |
| `consumer-analytics` | interno | Consumidor de analytics. |

### 6.4 Ejecución Local del BFF sin Docker

```bash
cd bff
./gradlew bootRun
```

Verificar:

```bash
curl -i -H "X-Secret-Gateway: secreto_local" http://localhost:8080/health
```

---

## 7. Endpoints de la API (BFF)

Todos los endpoints, excepto `/health`, requieren:
- `Authorization: Bearer <id_token>` validado contra Cognito.
- `X-Secret-Gateway: <secreto>` validado por `SecretGatewayFilter`.

La columna **Tipo** indica el patrón de integración:
- **Sync:** el BFF invoca Lambda o consulta DynamoDB y espera respuesta.
- **Async SNS:** el BFF publica en SNS y responde `202 Accepted`.
- **Async Kafka:** el BFF publica en Kafka y responde con estado inicial.

### Públicos

| Método | Ruta | Tipo | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/health` | Sync | Health check del BFF. |

### Identidad

| Método | Ruta | Rol | Tipo | Descripción |
| :--- | :--- | :--- | :--- | :--- |
| `GET` | `/api/me` | Autenticado | Sync | Devuelve subject, email y roles del token. |

### Admin

| Método | Ruta | Tipo | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/admin/courses` | Sync (Lambda) | Lista todos los cursos. |
| `POST` | `/api/admin/courses` | Async SNS | Crea curso (`202 Accepted`). |
| `PUT` | `/api/admin/courses/{id}/teacher` | Async SNS | Reasigna profesor. |
| `PUT` | `/api/admin/courses/{id}/price` | Async SNS | Actualiza precio del curso. |
| `DELETE` | `/api/admin/courses/{id}` | Async SNS | Elimina curso. |
| `GET` | `/api/admin/courses/{id}/students` | Sync (Lambda) | Lista alumnos inscritos. |
| `POST` | `/api/admin/courses/{id}/enrollments` | Async SNS | Inscribe alumno. |
| `POST` | `/api/admin/reports/generate` | Async SNS | Genera reporte. |
| `GET` | `/api/admin/payments` | Sync (DynamoDB) | Lista todos los pagos. |

### Teacher

| Método | Ruta | Tipo | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/teacher/courses` | Sync (Lambda) | Cursos del profesor. |
| `GET` | `/api/teacher/courses/{id}/students` | Sync (Lambda) | Alumnos del curso. |
| `POST` | `/api/teacher/courses/{id}/enrollments` | Async SNS | Inscribe alumno. |
| `GET` | `/api/teacher/courses/{id}/tasks` | Sync (Lambda) | Tareas del curso. |
| `POST` | `/api/teacher/courses/{id}/tasks` | Async SNS | Crea tarea. |

### Student

| Método | Ruta | Tipo | Descripción |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/student/courses` | Sync (Lambda) | Cursos inscritos. |
| `GET` | `/api/student/courses/available` | Sync (Lambda) | Cursos disponibles. |
| `POST` | `/api/student/courses/{id}/enroll` | Async SNS | Auto-inscripción en cursos gratis. |
| `GET` | `/api/student/courses/{id}/tasks` | Sync (Lambda) | Tareas de un curso. |
| `GET` | `/api/student/tasks` | Sync (Lambda) | Todas las tareas del alumno. |
| `POST` | `/api/student/courses/{id}/pay` | Async Kafka | Inicia pago y retorna `paymentId` con estado `pending`. |
| `GET` | `/api/student/payments/{paymentId}` | Sync (DynamoDB) | Consulta estado del pago para polling. |
| `GET` | `/api/student/payments` | Sync (DynamoDB) | Historial de pagos del alumno. |

### Ejemplo: Iniciar Pago

```bash
curl -X POST https://<api-gateway>/api/student/courses/1/pay \
  -H "Authorization: Bearer $ID_TOKEN" \
  -H "X-Secret-Gateway: $GATEWAY_SECRET"
```

Respuesta:

```json
{
  "id": "uuid-payment-id",
  "course_id": 1,
  "course_name": "Desarrollo Cloud Native",
  "student_id": "alumno@duoc.cl",
  "amount": 10000,
  "currency": "CLP",
  "status": "pending",
  "failure_reason": null,
  "created_at": "2026-01-01T00:00:00Z",
  "updated_at": "2026-01-01T00:00:00Z"
}
```

---

## 8. Detalle de los Consumidores Kafka (Node.js)

### 8.1 `consumer-payments`

- **Tópico:** `payment.initiated`
- **Grupo:** `payments`
- **Lógica:**
  - Crea item en `PaymentsTable` con `status: pending`.
  - Simula retraso de pasarela bancaria.
  - Publica en SNS con `action: STUDENT_ENROLL` para que Lambda inscriba al alumno en Supabase.
  - Actualiza `PaymentsTable` a `status: completed`.
  - En caso de error, actualiza a `status: failed` con `failure_reason`.

### 8.2 `consumer-notifications`

- **Tópico:** `payment.initiated`
- **Grupo:** `NotificacionesTable` / `notificaciones`
- **Lógica:**
  - Envía petición HTTP POST a API externa (Linode) con el resumen del pago.
  - Guarda registro de auditoría en `NotificacionesTable`.
  - Implementa idempotencia con `ConditionExpression: attribute_not_exists(PK)`.

### 8.3 `consumer-analytics`

- **Tópico:** `payment.initiated`
- **Grupo:** `analytics`
- **Lógica:**
  - Extrae datos del evento (monto, curso, estudiante).
  - Guarda métrica en `AnalyticsTable` para reportería.

Cada consumidor expone un endpoint `/health` para verificar su estado.

---

## 9. Base de Datos

### 9.1 Supabase (PostgreSQL)

La persistencia relacional vive en Supabase y es gestionada por las Lambdas consumidoras del repositorio `CloudLambda`. El BFF no abre conexiones JDBC en este patrón: las lecturas se resuelven invocando Lambda y las escrituras CRUD se resuelven publicando eventos en SNS que terminan en Lambdas que escriben en la base de datos.

| Tabla | Columnas principales |
| :--- | :--- |
| `courses` | `id`, `name`, `description`, `teacher_id`, `price`, `created_at` |
| `enrollments` | `id`, `course_id`, `student_id`, `created_at` |
| `tasks` | `id`, `course_id`, `title`, `description`, `due_date`, `created_at` |

Los campos `teacher_id` y `student_id` almacenan el email del usuario de Cognito.

### 9.2 DynamoDB (NoSQL)

| Tabla | Uso |
| :--- | :--- |
| `PaymentsTable` | Estado de pagos (`pending`, `completed`, `failed`). |
| `NotificacionesTable` | Auditoría de notificaciones enviadas. |
| `AnalyticsTable` | Métricas de eventos de pago para análisis. |

---

## 10. Despliegue y CI/CD

### 10.1 BFF (Spring Boot)

El despliegue del BFF está automatizado con GitHub Actions:

```text
push a main
   |
   +--> JDK 21 + build con Gradle (bootJar)
   |
   +--> Construye imagen consumidores kafka
   |
   +--> Construye imagen BFF
   |
   +--> Push a GHCR (ghcr.io/gaboemi-duoc/cloudevaluacion:latest)
   |
   +--> SSH a EC2
         +-- docker-compose pull
         +-- docker-compose up -d
```

### 10.2 Consumidores Node.js

Cada consumidor tiene su propio pipeline que construye y sube la imagen a GHCR:
- `ghcr.io/gaboemi-duoc/consumer-payments:latest`
- `ghcr.io/gaboemi-duoc/consumer-notifications:latest`
- `ghcr.io/gaboemi-duoc/consumer-analytics:latest`

El `docker-compose.yml` en EC2 descarga y levanta los contenedores.

### 10.3 Secrets necesarios en GitHub

| Secret | Descripción |
| :--- | :--- |
| `EC2_SSH_KEY` | Llave `.pem` para SSH a EC2. |
| `GH_CR_PAT` | Personal Access Token para pull desde GHCR. |
| `API_GATEWAY_SECRET` | Secreto compartido con API Gateway. |
| `COGNITO_ISSUER_URI` | Issuer URI del User Pool. |
| `SNS_TOPIC_ARN` | ARN del topic SNS de eventos. |
| `AWS_REGION` | Región de AWS. |
| `AWS_ACCESS_KEY_ID` | Credencial IAM (recomendado: rol IAM en EC2). |
| `AWS_SECRET_ACCESS_KEY` | Credencial IAM (recomendado: rol IAM en EC2). |
| `AWS_SESSION_TOKEN` | Token de sesión si aplica. |
| `NOTIFICATION_API_KEY` | API Key del servicio externo de notificaciones. |

### 10.4 Configuración de API Gateway

1. Crear un HTTP API en AWS API Gateway.
2. Configurar la integración apuntando a `http://<ec2-public-dns>:80`.
3. Crear una ruta `ANY /api/{proxy+}` con autorización `None` (el backend valida el JWT).
4. En **Request parameters → Add header**, mapear:
   - **Header:** `X-Secret-Gateway`
   - **Value:** `$stageVariables.gatewaySecret`
5. En **Stage variables**, definir `gatewaySecret` con el mismo valor que `API_GATEWAY_SECRET` en EC2.
6. Configurar CORS:
   - **Access-Control-Allow-Origin:** dominios del frontend.
   - **Access-Control-Allow-Methods:** `GET, POST, PUT, DELETE, OPTIONS`.
   - **Access-Control-Allow-Headers:** `Authorization, Content-Type, X-Secret-Gateway`.

---

## 11. Seguridad

### 11.1 Capas de Defensa

| Capa | Componente | Protege contra |
| :--- | :--- | :--- |
| **1** | API Gateway | Exposición directa de EC2, rate limiting. |
| **2** | `SecretGatewayFilter` | Peticiones fuera de API Gateway. |
| **3** | `BearerTokenAuthenticationFilter` | Tokens falsificados o expirados. |
| **4** | `CognitoJwtAuthenticationConverter` | Escalada de privilegios por manipulación de roles. |
| **5** | `@PreAuthorize` | Acceso no autorizado a endpoints. |
| **6** | SNS + Filter Policy | Enrutamiento de eventos solo a consumidores interesados. |
| **7** | Grupos Kafka independientes | Procesamiento desacoplado e idempotente por consumidor. |

### 11.2 Buenas Prácticas Implementadas

- PKCE en el flujo de login del frontend.
- Validación de firma JWT con JWKS de Cognito.
- Sin `client_secret` en el frontend.
- `X-Secret-Gateway` como control de origen para EC2.
- Separación de responsabilidades: BFF = productor; Lambda/consumidores = procesamiento y acceso a datos.
- Idempotencia en consumidores Kafka.
- IAM Roles recomendados sobre credenciales estáticas.

---

## 12. Recursos

- Spring Boot Documentation
- Spring Security OAuth 2.0 Resource Server
- Spring for Apache Kafka
- Apache Kafka Documentation
- AWS Cognito Developer Guide
- AWS API Gateway HTTP APIs
- AWS SNS Developer Guide
- AWS SQS Developer Guide
- AWS Lambda Developer Guide
- AWS SDK for Java v2
- AWS SDK for JavaScript v3
- Supabase Database Documentation

---

## Autor

**Gabriel Jeria**  
**Luciano Ortiz**

Asignatura: **DSY1107 Desarrollo Cloud Native**  
Evaluación Parcial N° 3 - 2026