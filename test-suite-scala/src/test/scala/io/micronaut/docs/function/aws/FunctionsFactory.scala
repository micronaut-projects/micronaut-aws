package io.micronaut.docs.function.aws

import io.micronaut.context.annotation.Factory
import io.micronaut.function.FunctionBean

import java.util.function.Function

@Factory
class FunctionsFactory:

  @FunctionBean("reverse")
  def reverse(): Function[String, String] = _.reverse
