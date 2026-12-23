package com.tomatolive.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMqConfig {

    public static final String DISPATCH_EXCHANGE = "tomatolive.dispatch.exchange";
    public static final String DISPATCH_QUEUE = "tomatolive.dispatch.queue";
    public static final String DISPATCH_RETRY_QUEUE = "tomatolive.dispatch.retry.queue";
    public static final String DISPATCH_DLX = "tomatolive.dispatch.dlx";
    public static final String DISPATCH_DLQ = "tomatolive.dispatch.dlq";

    public static final String ROUTING_KEY_DISPATCH = "dispatch.order";
    public static final String ROUTING_KEY_RETRY = "dispatch.retry";
    public static final String ROUTING_KEY_DLQ = "dispatch.dlq";

    @Bean
    public DirectExchange dispatchExchange() {
        return new DirectExchange(DISPATCH_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange dispatchDeadLetterExchange() {
        return new DirectExchange(DISPATCH_DLX, true, false);
    }

    @Bean
    public Queue dispatchQueue() {
        return QueueBuilder.durable(DISPATCH_QUEUE)
                .withArgument("x-dead-letter-exchange", DISPATCH_DLX)
                .withArgument("x-dead-letter-routing-key", ROUTING_KEY_DLQ)
                .build();
    }

    @Bean
    public Queue dispatchRetryQueue() {
        return QueueBuilder.durable(DISPATCH_RETRY_QUEUE)
                .withArgument("x-dead-letter-exchange", DISPATCH_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", ROUTING_KEY_DISPATCH)
                .build();
    }

    @Bean
    public Queue dispatchDeadLetterQueue() {
        return QueueBuilder.durable(DISPATCH_DLQ).build();
    }

    @Bean
    public Binding dispatchQueueBinding() {
        return BindingBuilder.bind(dispatchQueue()).to(dispatchExchange()).with(ROUTING_KEY_DISPATCH);
    }

    @Bean
    public Binding dispatchRetryBinding() {
        return BindingBuilder.bind(dispatchRetryQueue()).to(dispatchExchange()).with(ROUTING_KEY_RETRY);
    }

    @Bean
    public Binding dispatchDlqBinding() {
        return BindingBuilder.bind(dispatchDeadLetterQueue()).to(dispatchDeadLetterExchange()).with(ROUTING_KEY_DLQ);
    }

    @Bean
    public MessageConverter jacksonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory, MessageConverter messageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(messageConverter);
        template.setMandatory(true);
        return template;
    }
}
