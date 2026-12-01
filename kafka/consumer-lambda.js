
const { Kafka } = require('kafkajs');
const { LambdaClient, InvokeCommand } = require('@aws-sdk/client-lambda');

const topic = process.env.KAFKA_TOPIC || 'cloudlambda';
const brokers = (process.env.KAFKA_BROKERS || '127.0.0.1:9092').split(',');
const functionName = process.env.LAMBDA_FUNCTION_NAME;

if (!functionName) throw new Error('Falta LAMBDA_FUNCTION_NAME');

const kafka = new Kafka({ clientId: 'cloudlambda-to-lambda', brokers });
const consumer = kafka.consumer({ groupId: 'cloudlambda-to-lambda-group' });
const lambda = new LambdaClient({ region: process.env.AWS_REGION || 'us-east-1' });

async function run() {
  await consumer.connect();
  await consumer.subscribe({ topic, fromBeginning: false });
  console.log(`Consumidor Lambda conectado: ${topic} -> ${functionName}`);

  await consumer.run({
    eachMessage: async ({ topic, partition, message }) => {
      const raw = message.value?.toString();
      if (!raw) return;
      const event = JSON.parse(raw);
      const result = await lambda.send(new InvokeCommand({
        FunctionName: functionName,
        InvocationType: 'Event',
        Payload: Buffer.from(JSON.stringify(event))
      }));
      if (result.StatusCode !== 202) throw new Error(`Lambda no aceptó el evento: ${result.StatusCode}`);
      console.log(JSON.stringify({ consumer: 'lambda', topic, partition, offset: message.offset, status: 'forwarded' }));
    }
  });
}

run().catch(async error => {
  console.error(error);
  try { await consumer.disconnect(); } catch {}
  process.exit(1);
});
