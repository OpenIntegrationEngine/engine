// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: 2026 Nico Piel <nicopiel@mailbox.org>

package com.mirth.connect.plugins;

import java.util.Map;

/**
 * A server plugin that adds entries to the Velocity context used by
 * {@link com.mirth.connect.server.util.TemplateValueReplacer} to resolve <code>${...}</code>
 * references in connector properties.
 *
 * Entries are added after the configuration map and the global map, so keys from those maps do
 * not hide them. Values from the message maps (source, channel, connector, response) are loaded
 * later and still take precedence, as they do for every other key.
 *
 * {@link #getReplacementContext()} is called for every replacement, so it must be cheap and
 * thread-safe. Return objects that resolve their values lazily rather than computing everything up
 * front.
 */
public interface ValueReplacerPlugin extends ServerPlugin {

    /**
     * Returns the entries to add to the replacement context, keyed by the name they are referenced
     * by in templates. May return null or an empty map.
     */
    public Map<String, Object> getReplacementContext();
}
