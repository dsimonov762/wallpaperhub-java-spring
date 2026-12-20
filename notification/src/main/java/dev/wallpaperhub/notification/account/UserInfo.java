package dev.wallpaperhub.notification.account;

/** What notification needs to know of a user of account-service: who, how to address him, and in which language. */
public record UserInfo(String id, String displayName, String email, String locale) {}
