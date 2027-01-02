package io.micronaut.docs.function.aws

//tag::clazz[]
import io.micronaut.function.FunctionBean
import org.slf4j.LoggerFactory

import java.util.function.Consumer

@FunctionBean("eventlogger")
class EventLogger extends Consumer[String]:

  private val log = LoggerFactory.getLogger(classOf[EventLogger])

  override def accept(input: String): Unit = log.info("Received: {}", input)
//end::clazz[]
