package io.micronaut.aws.sdk.v2

import spock.lang.Specification
import spock.lang.Unroll

class ConfigurationPropertiesReferenceSpec extends Specification {

    @Unroll
    void "the configuration reference lists #property for #type"() {
        expect:
        table(type).contains("| `+$property+`")

        where:
        type                                                              | property
        'software.amazon.awssdk.http.apache.ApacheHttpClient$Builder'     | 'aws.apache-client.max-connections'
        'software.amazon.awssdk.http.apache5.Apache5HttpClient$Builder'   | 'aws.apache-client.max-connections'
        'software.amazon.awssdk.http.apache.ProxyConfiguration$Builder'   | 'aws.apache-client.proxy.endpoint'
        'software.amazon.awssdk.http.apache5.ProxyConfiguration$Builder'  | 'aws.apache-client.proxy.endpoint'
        'software.amazon.awssdk.http.crt.AwsCrtHttpClient$Builder'        | 'aws.crt-client.max-concurrency'
        'software.amazon.awssdk.http.crt.AwsCrtAsyncHttpClient$Builder'   | 'aws.crt-client.max-concurrency'
    }

    private static String table(String type) {
        List<String> tables = ConfigurationPropertiesReferenceSpec.classLoader
                .getResources('META-INF/config-properties.adoc')
                .toList()
                .collectMany { it.getText('UTF-8').split('<<<').toList() }
                .findAll { it.contains("<a id=\"$type\"") }
        assert tables.size() == 1
        tables.first()
    }
}
