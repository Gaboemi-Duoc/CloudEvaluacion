
const { Kafka } = require('kafkajs');

const topic = process.env.KAFKA_TOPIC || 'cloudlambda';
const brokers = (process.env.KAFKA_BROKERS || '127.0.0.1:9092').split(',');
const kafka = new Kafka({ clientId: 'cloudlambda-payment-b', brokers });
const consumer = kafka.consumer({ groupId: 'cloudlambda-payment-b-group' });

async function run() {
  await consumer.connect();
  await consumer.subscribe({ topic, fromBeginning: false });
  console.log(`Consumidor de pagos B conectado: ${topic}`);

  await consumer.run({
    eachMessage: async ({ partition, message }) => {
      if (!message.value) return;
      const event = JSON.parse(message.value.toString());
      const type = String(event.type || event.eventType || event.action || '').toUpperCase();
      if (!type.includes('PAYMENT') && !event.payment) return;

      const payment = event.payment || event.data || event;
      if (!payment.id && !payment.paymentId) throw new Error('Evento de pago sin id/paymentId');

      console.log(JSON.stringify({
        consumer: 'payment-b',
        partition,
        paymentId: payment.id || payment.paymentId,
        stage: 'PAYMENT_AUDITED'
      }));
    }
  });
}

run().catch(async error => {
  console.error(error);
  try { await consumer.disconnect(); } catch {}
  process.exit(1);
});
