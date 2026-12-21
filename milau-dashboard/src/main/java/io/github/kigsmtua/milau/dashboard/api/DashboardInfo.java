package io.github.kigsmtua.milau.dashboard.api;

/**
 * What a dashboard client needs to know before it shows anything.
 *
 * @param apiVersion the API version, {@value DashboardApi#API_VERSION}
 * @param readOnly whether every change, such as requeueing a job, is refused
 * @param recurringJobs whether the storage keeps recurring jobs
 * @param user the signed-in user, or {@code null} when the dashboard has no authentication
 */
public record DashboardInfo(String apiVersion, boolean readOnly, boolean recurringJobs, String user) {
}
