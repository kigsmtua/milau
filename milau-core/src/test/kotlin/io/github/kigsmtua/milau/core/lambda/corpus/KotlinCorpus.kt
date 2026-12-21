// The Kotlin half of the lambda corpus: job lambdas as the Kotlin compiler writes them. The Java
// tests in JobLambdasTest turn each into a job and run it.
package io.github.kigsmtua.milau.core.lambda.corpus

import io.github.kigsmtua.milau.core.client.IocJobLambda
import io.github.kigsmtua.milau.core.client.JobLambda
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Greeter
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Order
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Priority
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Repository
import java.math.BigDecimal

/** A Kotlin service. */
open class KotlinGreeter {
    fun greet(name: String, times: Int) = Corpus.record("KotlinGreeter.greet", name, times)

    fun nullable(name: String?) = Corpus.record("KotlinGreeter.nullable", name)

    fun withDefault(name: String, times: Int = 3) = Corpus.record("KotlinGreeter.withDefault", name, times)
}

/** A Kotlin data class argument. */
data class Parcel(val id: String, val weight: Long)

/** A Kotlin object with a static method. */
object KotlinJobs {
    @JvmStatic
    fun ship(parcel: Parcel) = Corpus.record("KotlinJobs.ship", parcel)
}

/** A top-level function: a static method of KotlinCorpusKt. */
fun topLevel(key: String) = Corpus.record("topLevel", key)

/** Lambdas written in Kotlin. */
class KotlinCorpus(private val greeter: Greeter) {

    private val suffix = "from a field"

    fun capturedLocals(name: String, times: Int): JobLambda {
        val service = KotlinGreeter()
        return JobLambda { service.greet(name, times) }
    }

    fun constants(): JobLambda = JobLambda { greeter.greetTwice("constant", 7) }

    fun field(): JobLambda = JobLambda { greeter.greet(suffix) }

    fun ioc(name: String): IocJobLambda<KotlinGreeter> = IocJobLambda { it.greet(name, 2) }

    fun iocMethodReference(): IocJobLambda<Greeter> = IocJobLambda(Greeter::nothing)

    fun boundMethodReference(): JobLambda = JobLambda(greeter::nothing)

    fun primitives(): JobLambda {
        val z = true
        val b: Byte = 1
        val c = 'k'
        val s: Short = 2
        val i = 3
        val l = 4L
        val f = 5.5f
        val d = 6.25
        return JobLambda { greeter.primitives(z, b, c, s, i, l, f, d) }
    }

    fun record(): JobLambda {
        val order = Order("o-1", BigDecimal("9.99"), listOf("a", "b"))
        return JobLambda { greeter.order(order) }
    }

    fun enumConstant(): JobLambda = JobLambda { greeter.priority(Priority.HIGH) }

    fun list(): JobLambda {
        val orders = listOf(Order("o-2", BigDecimal.ONE, listOf()))
        return JobLambda { greeter.orders(orders) }
    }

    fun <T> generic(repository: Repository<T>, item: T): JobLambda = JobLambda { repository.save(item) }

    fun nullArgument(): JobLambda {
        val name: String? = null
        val service = KotlinGreeter()
        return JobLambda { service.nullable(name) }
    }

    fun dataClass(): JobLambda {
        val parcel = Parcel("p-1", 12)
        return JobLambda { KotlinJobs.ship(parcel) }
    }

    fun topLevelFunction(): JobLambda = JobLambda { topLevel("top") }

    fun defaultArgument(): JobLambda {
        val service = KotlinGreeter()
        return JobLambda { service.withDefault("default") }
    }

    fun stringTemplate(name: String): JobLambda = JobLambda { greeter.greet("hello $name") }
}
