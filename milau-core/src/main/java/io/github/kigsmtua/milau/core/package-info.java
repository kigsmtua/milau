/**
 * Milau core: job model, client API and storage SPI.
 *
 * <ul>
 *   <li>{@link io.github.kigsmtua.milau.core.job}: the immutable job model and its state machine.
 *   <li>{@link io.github.kigsmtua.milau.core.client}: the API applications use to create jobs.
 *   <li>{@link io.github.kigsmtua.milau.core.json}: the pluggable JSON mapper and the job
 *       descriptor format.
 *   <li>{@link io.github.kigsmtua.milau.core.storage}: the storage SPI every provider implements.
 *   <li>{@link io.github.kigsmtua.milau.core.storage.memory}: the in-memory provider for tests and
 *       local development.
 * </ul>
 *
 * <p>The package root follows the placeholder {@code milauGroup} and will move with it once the
 * organisation domain is decided.
 */
package io.github.kigsmtua.milau.core;
