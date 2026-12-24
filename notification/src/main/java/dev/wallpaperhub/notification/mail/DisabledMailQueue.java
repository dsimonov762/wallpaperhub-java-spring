package dev.wallpaperhub.notification.mail;

import java.time.Duration;
import java.util.List;

/** What stands in for the queue when {@code notification.mail.enabled=false}: no mail is made, nothing is kept. */
final class DisabledMailQueue implements MailQueue {

    @Override
    public boolean enqueue(MailJob job) {
        return false;
    }

    @Override
    public List<MailJob> claim(int max, Duration lease) {
        return List.of();
    }

    @Override
    public void done(MailJob job) {}

    @Override
    public void retry(MailJob job, Duration delay) {}

    @Override
    public void deadLetter(MailJob job, String reason) {}

    @Override
    public long depth() {
        return 0;
    }

    @Override
    public long deadLetters() {
        return 0;
    }
}
