package alumno.gaboemi.cloudevaluacion.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic paymentInitiatedTopic(@Value("${app.kafka.topic.payments}") String name) {
        return TopicBuilder.name(name)
                .partitions(3)
                .replicas(3)
                .build();
    }

}