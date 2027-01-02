package io.micronaut.docs.function.client.aws.methodnamed

//tag::clazz[]
import io.micronaut.function.client.FunctionClient

@FunctionClient
trait AnalyticsClient:

  def analytics(productId: String): String
//end::clazz[]
