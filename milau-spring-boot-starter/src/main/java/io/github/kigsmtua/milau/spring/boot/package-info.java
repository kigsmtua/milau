/**
 * Spring Boot auto-configuration for Milau: the job clients, storage selection, the background job
 * server with its lifecycle, a {@link io.github.kigsmtua.milau.core.lambda.JobActivator} that
 * resolves beans, and {@link io.github.kigsmtua.milau.core.client.Recurring} scanning. See
 * {@link io.github.kigsmtua.milau.spring.boot.MilauAutoConfiguration}.
 *
 * <p>The package root follows the placeholder {@code milauGroup} and will move with it once the
 * organisation domain is decided.
 */
package io.github.kigsmtua.milau.spring.boot;
