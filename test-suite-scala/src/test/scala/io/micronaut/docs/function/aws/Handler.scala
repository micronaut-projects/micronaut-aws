package io.micronaut.docs.function.aws

//tag::clazz[]
import io.micronaut.context.env.Environment
import io.micronaut.core.annotation.Introspected
import io.micronaut.function.aws.MicronautRequestStreamHandler

@Introspected
class Handler extends MicronautRequestStreamHandler:

  override protected def resolveFunctionName(env: Environment): String = "eventlogger"
//end::clazz[]
