package com.tomatolive.dispatch.worker;

import com.rabbitmq.client.Channel;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.DispatchMessage;
import com.tomatolive.dispatch.service.DispatchService;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final DispatchService dispatchService;
    private final MeterRegistry meterRegistry;

    public DispatchWorker(DispatchService dispatchService, MeterRegistry meterRegistry) {
        this.dispatchService = dispatchService;
        this.meterRegistry = meterRegistry;
    }

    @RabbitListener(queues = RabbitMqConfig.DISPATCH_QUEUE)
    public void handleDispatchMessage(
            DispatchMessage message,
            Channel channel,
            @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag
    ) throws IOException {
        try {
            dispatchService.dispatch(message);
            channel.basicAck(deliveryTag, false);
        } catch (Exception ex) {
            meterRegistry.counter("tomatolive.dispatch.failures", "reason", "worker_exception").increment();
            log.error("Dispatch worker failed processing order={} attempt={}, sending to DLQ",
                    message.orderId(), message.attemptNumber(), ex);
            channel.basicNack(deliveryTag, false, false);
        }
    }
}
