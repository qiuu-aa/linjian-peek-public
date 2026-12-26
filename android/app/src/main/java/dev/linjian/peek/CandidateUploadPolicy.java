package dev.linjian.peek;

final class CandidateUploadPolicy {
    private CandidateUploadPolicy() {}

    static boolean isRetryableType(String type) {
        return "long_app_session_candidate".equals(type) || "morning_return_candidate".equals(type) || "late_night_active_candidate".equals(type);
    }

    static boolean mayRetry(boolean allowed, int attempt, int response, long elapsed, long now, long expires) {
        return allowed && attempt == 0 && elapsed >= 0 && elapsed <= 15000
                && (expires == 0 || expires - now > 1250)
                && (response == 0 || response == 502 || response == 503 || response == 504);
    }
}
