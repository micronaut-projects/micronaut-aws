package io.micronaut.docs.function.aws

import com.amazonaws.services.lambda.runtime.ClientContext
import com.amazonaws.services.lambda.runtime.CognitoIdentity
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.LambdaLogger

/**
 * A Lambda context which only knows the name of the function.
 */
class StubContext(functionName: String) extends Context:

  override def getAwsRequestId: String = null

  override def getLogGroupName: String = null

  override def getLogStreamName: String = null

  override def getFunctionName: String = functionName

  override def getFunctionVersion: String = null

  override def getInvokedFunctionArn: String = null

  override def getIdentity: CognitoIdentity = null

  override def getClientContext: ClientContext = null

  override def getRemainingTimeInMillis: Int = 0

  override def getMemoryLimitInMB: Int = 0

  override def getLogger: LambdaLogger = null
