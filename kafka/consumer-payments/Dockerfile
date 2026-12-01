# Usar una imagen ligera de Node.js
FROM node:20-alpine

# Establecer el directorio de trabajo
WORKDIR /app

# Copiar solo los archivos de dependencias primero (para aprovechar la caché de Docker)
COPY package*.json ./

# Instalar solo dependencias de producción
RUN npm ci --omit=dev

# Copiar el resto del código fuente
COPY . .

# Exponer el puerto del servidor Express (Health check)
EXPOSE 8082

# Comando para iniciar el microservicio
CMD ["npm", "start"]