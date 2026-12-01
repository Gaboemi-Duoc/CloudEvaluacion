const { Kafka } = require('kafkajs');

const topic = process.env.KAFKA_TOPIC || 'cloudlambda';
const brokers = (process.env.KAFKA_BROKERS || '127.0.0.1:9092').split(',');
const kafka = new Kafka({ clientId: 'cloudlambda-payment-a', brokers });
const consumer = kafka.consumer({ groupId: 'cloudlambda-payment-a-group' });

async function run() {
  await consumer.connect();
  await consumer.subscribe({ topic, fromBeginning: false });
  console.log('Consumidor A conectado. Procesando pagos...');

  await consumer.run({
    eachMessage: async ({ partition, message }) => {
      if (!message.value) return;

      let event;
      try {
        event = JSON.parse(message.value.toString());
      } catch {
        console.log(JSON.stringify({
          consumer: 'payment-a',
          stage: 'PAYMENT_A_REJECTED',
          reason: 'INVALID_JSON'
        }));
        return;
      }

      const type = String(event.type || event.eventType || event.action || '').toUpperCase();
      if (!type.includes('PAYMENT') && !event.payment && !(event.data && event.data.payment)) return;

      const payment = event.payment || (event.data && event.data.payment) || event.data || {};
      const paymentId = payment.id || payment.paymentId;
      const amount = Number(payment.amount);
      const currency = String(payment.currency || '').toUpperCase();
      const errors = [];

      if (!paymentId) errors.push('MISSING_PAYMENT_ID');
      if (payment.amount === undefined || payment.amount === null || !Number.isFinite(amount) || amount <= 0) errors.push('INVALID_AMOUNT');
      if (!/^[A-Z]{3}$/.test(currency)) errors.push('INVALID_CURRENCY');

      const approved = errors.length === 0;

      console.log(JSON.stringify({
        consumer: 'payment-a',
        partition,
        paymentId: paymentId || null,
        amount: Number.isFinite(amount) ? amount : null,
        currency: currency || null,
        decision: approved ? 'APPROVED' : 'REJECTED',
        errors,
        stage: approved ? 'PAYMENT_A_VALIDATED' : 'PAYMENT_A_REJECTED'
      }));
    }
  });
}

run().catch(async error => {
  console.error('Error en consumidor A:', error);
  try { await consumer.disconnect(); } catch {}
  process.exit(1);
});
