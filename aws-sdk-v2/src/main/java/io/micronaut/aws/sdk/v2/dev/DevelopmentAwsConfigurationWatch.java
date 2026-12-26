/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.aws.sdk.v2.dev;

import io.micronaut.aws.AWSConfiguration;
import io.micronaut.context.BeanContext;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.watch.BeanWatch;
import io.micronaut.context.watch.ReloadingConfigurationWatcher;
import io.micronaut.core.annotation.Internal;
import jakarta.annotation.PreDestroy;
import org.jspecify.annotations.Nullable;

/**
 * Restarts the application, in development mode only, for a change of the configuration under {@code aws}. The
 * credentials and region providers copied their values, and the clients and the SDK HTTP clients were built from
 * theirs, so that binding the configuration again in place reaches none of them. The restart releases those the change
 * concerns, through {@link io.micronaut.context.annotation.Retain#invalidatedBy()}, which only the restart for the
 * change does: a later one, for a class, no longer knows of it and would keep them.
 *
 * @author graemerocher
 * @since 5.2.0
 */
@Internal
@Context
@DevelopmentActive
final class DevelopmentAwsConfigurationWatch {

    private final @Nullable BeanWatch watch;

    /**
     * @param beanContext The context, whose configuration is watched
     */
    DevelopmentAwsConfigurationWatch(BeanContext beanContext) {
        watch = beanContext instanceof WatchableBeanContext watchable
            ? watchable.configuration(AWSConfiguration.PREFIX)
                .watchReloading(change -> ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART)
            : null;
    }

    /**
     * Stops watching, as the context stops.
     */
    @PreDestroy
    void close() {
        if (watch != null) {
            watch.close();
        }
    }
}
