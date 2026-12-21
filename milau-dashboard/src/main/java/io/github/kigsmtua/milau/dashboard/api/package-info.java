/**
 * The dashboard's API, independent of any HTTP server: {@link io.github.kigsmtua.milau.dashboard.api.DashboardApi}
 * reads and changes jobs, recurring jobs and servers through the storage SPI and answers with plain
 * records whose JSON form is the dashboard's REST API, version 1.
 *
 * <p>{@link io.github.kigsmtua.milau.dashboard.MilauDashboard} serves it over HTTP; a framework
 * integration or a hosted dashboard can serve the same API its own way.
 */
package io.github.kigsmtua.milau.dashboard.api;
