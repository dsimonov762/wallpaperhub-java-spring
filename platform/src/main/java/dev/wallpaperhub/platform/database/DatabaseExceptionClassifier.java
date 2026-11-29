package dev.wallpaperhub.platform.database;

import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ExceptionClassifier;

/** A database that cannot be reached is {@code 503 upstream.unavailable} on HTTP (chaos scenario postgres-down), not a 500. */
public class DatabaseExceptionClassifier implements ExceptionClassifier {

    @Override
    public AppException classify(Throwable failure) {
        return DatabaseFailures.isUnavailable(failure) ? AppException.dependencyDown("database") : null;
    }
}
