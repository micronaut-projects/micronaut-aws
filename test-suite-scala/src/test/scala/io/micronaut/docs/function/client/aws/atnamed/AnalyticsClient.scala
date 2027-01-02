package io.micronaut.docs.function.client.aws.atnamed

//tag::clazz[]
import io.micronaut.function.client.FunctionClient
import jakarta.inject.Named

@FunctionClient
trait AnalyticsClient:

  @Named("analytics") // <1>
  def visit(productId: String): String
//end::clazz[]
