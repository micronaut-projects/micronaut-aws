package io.micronaut.docs.function.aws

import io.micronaut.function.FunctionBean

import java.util.function.Function

@FunctionBean("uppercase")
class UpperCaseFunction extends Function[String, String]:

  override def apply(s: String): String = s.toUpperCase
