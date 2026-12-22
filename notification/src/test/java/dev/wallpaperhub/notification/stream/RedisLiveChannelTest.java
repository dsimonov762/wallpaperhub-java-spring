package dev.wallpaperhub.notification.stream;

import static org.assertj.core.api.Assertions.assertThat;

import dev.wallpaperhub.notification.Fixtures;
import dev.wallpaperhub.notification.RedisSupport;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** {@code inbox:live:{user}} on a real Redis: a published frame reaches the subscribers of that user and nobody else. */
@EnabledIf("dev.wallpaperhub.notification.RedisSupport#dockerAvailable")
class RedisLiveChannelTest {

    private StringRedisTemplate redis;
    private RedisMessageListenerContainer container;
    private RedisLiveChannel channel;

    @BeforeEach
    void setUp() throws Exception {
        redis = RedisSupport.freshRedis();
        container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getConnectionFactory());
        container.afterPropertiesSet();
        container.start();
        channel = new RedisLiveChannel(container);
    }

    @AfterEach
    void tearDown() throws Exception {
        container.destroy();
    }

    /** The subscription is made on another thread: publish until the first frame is there. */
    private void publishUntilReceived(String userId, String frame, List<String> received) {
        Eventually.until("the frame", () -> {
            redis.convertAndSend("inbox:live:" + userId, frame);
            return !received.isEmpty();
        });
    }

    @Test
    void aFrameReachesTheSubscriberOfTheUser() {
        List<String> alice = new CopyOnWriteArrayList<>();
        List<String> bob = new CopyOnWriteArrayList<>();
        channel.subscribe(Fixtures.ALICE, alice::add);
        channel.subscribe(Fixtures.BOB, bob::add);

        publishUntilReceived(Fixtures.ALICE, "{\"event\":\"notification\",\"id\":\"ntf_1\",\"data\":{}}", alice);

        assertThat(alice).first().asString().contains("ntf_1");
        assertThat(bob).isEmpty();
    }

    @Test
    void aClosedSubscriptionGetsNothingMore() throws InterruptedException {
        List<String> closed = new CopyOnWriteArrayList<>();
        List<String> open = new CopyOnWriteArrayList<>();
        LiveChannel.Subscription subscription = channel.subscribe(Fixtures.ALICE, closed::add);
        channel.subscribe(Fixtures.ALICE, open::add);
        publishUntilReceived(Fixtures.ALICE, "first", open);
        subscription.close();
        Thread.sleep(200);
        closed.clear();

        redis.convertAndSend("inbox:live:" + Fixtures.ALICE, "second");

        Eventually.until("the second frame", () -> open.contains("second"));
        assertThat(closed).isEmpty();
    }
}
