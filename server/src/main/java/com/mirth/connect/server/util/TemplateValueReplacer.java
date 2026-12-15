/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 * 
 * http://www.mirthcorp.com
 * 
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.server.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.velocity.VelocityContext;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.plugins.ValueReplacerPlugin;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ExtensionController;
import com.mirth.connect.util.ValueReplacer;

public class TemplateValueReplacer extends ValueReplacer {
    private static final Logger logger = LogManager.getLogger(TemplateValueReplacer.class);

    /**
     * Replaces variables in the template. Uses the default context along with the global channel
     * variable map.
     * 
     * @return The replaced template
     */
    public String replaceValues(String template, String channelId, String channelName) {
        if (hasReplaceableValues(template)) {
            VelocityContext context = getDefaultContext();
            context.put("channelId", channelId);
            context.put("channelName", channelName);
            loadContextFromMap(context, GlobalChannelVariableStoreFactory.getInstance().get(channelId).getVariables());
            return evaluate(context, template);
        } else {
            return template;
        }
    }

    /**
     * Replaces variables in a map
     */
    public Map<String, String> replaceValues(Map<String, String> template, String channelId, String channelName) {
        Map<String, String> replacedTemplate = new HashMap<String, String>();

        for (Entry<String, String> entry : template.entrySet()) {
            replacedTemplate.put(entry.getKey(), replaceValues(entry.getValue(), channelId, channelName));
        }

        return replacedTemplate;
    }

    /**
     * Replaces variables in the template. Uses the default context along with the global channel
     * variable map and the passed in map.
     * 
     * @return The replaced template
     */
    public String replaceValues(String template, String channelId, Map<String, Object> map) {
        if (hasReplaceableValues(template)) {
            VelocityContext context = getDefaultContext();
            context.put("channelId", channelId);
            loadContextFromMap(context, GlobalChannelVariableStoreFactory.getInstance().get(channelId).getVariables());
            loadContextFromMap(context, map);
            return evaluate(context, template);
        } else {
            return template;
        }
    }

    /**
     * Replaces variables in the template. Uses the default context along with the global channel
     * variable map and the passed in map.
     * 
     * @return The replaced template
     */
    public String replaceValues(String template, String channelId, String channelName, Map<String, Object> map) {
        if (hasReplaceableValues(template)) {
            VelocityContext context = getDefaultContext();
            context.put("channelId", channelId);
            context.put("channelName", channelName);
            loadContextFromMap(context, GlobalChannelVariableStoreFactory.getInstance().get(channelId).getVariables());
            loadContextFromMap(context, map);
            return evaluate(context, template);
        } else {
            return template;
        }
    }

    /**
     * Replaces all values in a list. Uses the default context along with the global channel
     * variable map.
     * 
     * @return void
     */
    public void replaceValuesInList(List<String> list, String channelId, String channelName) {
        for (int i = 0; i <= list.size() - 1; i++) {
            list.set(i, replaceValues(list.get(i), channelId, channelName));
        }
    }

    /**
     * Replaces all keys and values in a map. Uses the default context along with the global channel
     * map. The original map is not modified.
     * 
     * @return A cloned HashMap with all the replaced values.
     */
    public Map<String, List<String>> replaceKeysAndValuesInMap(Map<String, List<String>> map, String channelId, String channelName) {
        Map<String, List<String>> localMap = new HashMap<String, List<String>>();

        for (Entry<String, List<String>> entry : map.entrySet()) {
            String key = replaceValues(entry.getKey(), channelId, channelName);

            List<String> list = new ArrayList<>(entry.getValue());

            replaceValuesInList(list, channelId, channelName);

            localMap.put(key, list);
        }

        return localMap;
    }

    @Override
    protected VelocityContext getDefaultContext() {
        VelocityContext context = super.getDefaultContext();
        loadContextFromMap(context, ConfigurationController.getInstance().getConfigurationMap());
        loadContextFromMap(context, GlobalVariableStore.getInstance().getVariables());
        loadContextFromPlugins(context);
        return context;
    }

    /**
     * Adds the entries from all value replacer plugins. They are put into the context directly
     * rather than through loadContextFromMap, so they are not exposed through the $maps tool.
     */
    private void loadContextFromPlugins(VelocityContext context) {
        ExtensionController extensionController = ExtensionController.getInstance();
        Map<String, ValueReplacerPlugin> plugins = extensionController != null ? extensionController.getValueReplacerPlugins() : null;

        if (plugins == null) {
            return;
        }

        for (ValueReplacerPlugin plugin : plugins.values()) {
            try {
                Map<String, Object> entries = plugin.getReplacementContext();

                if (entries != null) {
                    for (Entry<String, Object> entry : entries.entrySet()) {
                        context.put(entry.getKey(), entry.getValue());
                    }
                }
            } catch (Exception e) {
                logger.warn("Value replacer plugin " + plugin.getPluginPointName() + " failed to provide its replacement context", e);
            }
        }
    }

    /**
     * Loads the connector message, global channel map, channel map, connector map and response map
     * into the passed context.
     * 
     * @return void
     */
    @Override
    protected void loadContextFromConnectorMessage(VelocityContext context, ConnectorMessage connectorMessage) {
        loadContextFromMap(context, GlobalChannelVariableStoreFactory.getInstance().get(connectorMessage.getChannelId()).getVariables());
        super.loadContextFromConnectorMessage(context, connectorMessage);
    }

    /**
     * Loads the message, global channel map, merged channel map, merged connector map and merged
     * response map into the passed context.
     * 
     * @return void
     */
    @Override
    protected void loadContextFromMessage(VelocityContext context, Message message) {
        loadContextFromMap(context, GlobalChannelVariableStoreFactory.getInstance().get(message.getChannelId()).getVariables());
        super.loadContextFromMessage(context, message);
    }
}
