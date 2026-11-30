const { Kafka } = require('kafkajs');
const { DynamoDBClient } = require('@aws-sdk/client-dynamodb');
const { DynamoDBDocumentClient, PutCommand } = require('@aws-sdk/lib-dynamodb');

const kafka = new Kafka({
    clientId: 'consumer-analytics',
    brokers: [process.env.KAFKA_BOOTSTRAP_SERVERS || 'kafka:9092']
});

const consumer = kafka.consumer({ groupId: 'analytics' });
const dynamoClient = new DynamoDBClient({ region: process.env.AWS_REGION || 'us-east-1' });
const docClient = DynamoDBDocumentClient.from(dynamoClient);

async function startKafkaConsumer() {
    try {
        await consumer.connect();
        await consumer.subscribe({ topic: 'payment.initiated', fromBeginning: false });

        await consumer.run({
            eachMessage: async ({ message, partition }) => {
                const event = JSON.parse(message.value.toString());
                console.log(`[Analytics] Registrando evento de pago ${event.paymentId}`);

                try {
                    await docClient.send(new PutCommand({
                        TableName: 'AnalyticsTable', // Asegúrate de que esta tabla exista en DynamoDB
                        Item: {
                            PK: `PAYMENT#${event.paymentId}`,
                            SK: `EVENT#${message.offset}`,
                            paymentId: event.paymentId,
                            courseId: event.courseId.toString(),
                            courseName: event.courseName, // <-- Guardamos el nombre del curso
                            studentId: event.studentId,
                            amountCents: event.amountCents,
                            createdAt: event.createdAt,   // <-- Guardamos la fecha original
                            processedAt: new Date().toISOString()
                        }
                    }));
                    console.log(`[Analytics] Evento persistido en DynamoDB`);
                } catch (err) {
                    console.error('[Analytics] Error al guardar en DynamoDB:', err);
                }
            }
        });
    } catch (error) {
        console.error("[Analytics] Kafka connection failed:", error);
        setTimeout(startKafkaConsumer, 5000);
    }
}

module.exports = { startKafkaConsumer };