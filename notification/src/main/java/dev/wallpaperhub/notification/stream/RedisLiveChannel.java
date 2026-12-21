package dev.wallpaperhub.notification.stream;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Pub/sub on one shared subscription connection of a {@link RedisMessageListenerContainer}; every instance with a connection of the user is subscribed. */
public class RedisLiveChannel implements LiveChannel {

    private static final String PREFIX = "inbox:live:";

    private final RedisMessageListenerContainer container;

    public RedisLiveChannel(RedisMessageListenerContainer container) {
        this.container = container;
    }

    @Override
    public Subscription subscribe(String userId, Consumer<String> frames) {
        ChannelTopic topic = new ChannelTopic(PREFIX + userId);
        MessageListener listener =
                (message, pattern) -> frames.accept(new String(message.getBody(), StandardCharsets.UTF_8));
        container.addMessageListener(listener, topic);
        return () -> container.removeMessageListener(listener, topic);
    }
}
