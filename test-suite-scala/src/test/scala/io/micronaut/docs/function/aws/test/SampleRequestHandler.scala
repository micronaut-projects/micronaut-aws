package io.micronaut.docs.function.aws.test

//tag::clazz[]
import io.micronaut.context.ApplicationContext
import io.micronaut.function.aws.LambdaApplicationContextBuilder
import io.micronaut.function.aws.MicronautRequestHandler

// Used in tests
class SampleRequestHandler(applicationContext: ApplicationContext)
  extends MicronautRequestHandler[String, String](applicationContext):

  // Used in AWS
  def this() = this(LambdaApplicationContextBuilder().build())

  override def execute(input: String): String = s"Hello $input"
//end::clazz[]
