package dev.wallpaperhub.catalog;

import com.mongodb.MongoSocketException;
import com.mongodb.MongoTimeoutException;
import dev.wallpaperhub.platform.problem.AppException;
import dev.wallpaperhub.platform.problem.ExceptionClassifier;

/** A MongoDB that cannot be reached is {@code 503 upstream.unavailable} on HTTP, not a 500. */
class MongoExceptionClassifier implements ExceptionClassifier {

    @Override
    public AppException classify(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof MongoTimeoutException || cause instanceof MongoSocketException) {
                return AppException.dependencyDown("mongodb");
            }
        }
        return null;
    }
}
