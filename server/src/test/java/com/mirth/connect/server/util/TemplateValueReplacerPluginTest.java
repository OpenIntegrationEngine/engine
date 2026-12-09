// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: 2026 Nico Piel <nicopiel@mailbox.org>

package com.mirth.connect.server.util;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.testing.StaticOverride;
import com.mirth.connect.plugins.ValueReplacerPlugin;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.server.controllers.ExtensionController;

public class TemplateValueReplacerPluginTest {

    private static final String CHANNEL_ID = "a1b2c3d4-0000-0000-0000-000000000000";

    private StaticOverride factoryOverride;
    private Map<String, ValueReplacerPlugin> plugins;
    private Map<String, String> configurationMap;
    private ExtensionController extensionController;
    private TemplateValueReplacer replacer;

    @Before
    public void setUp() {
        plugins = new LinkedHashMap<String, ValueReplacerPlugin>();
        configurationMap = new HashMap<String, String>();

        ControllerFactory controllerFactory = mock(ControllerFactory.class);

        ConfigurationController configurationController = mock(ConfigurationController.class);
        when(configurationController.getConfigurationMap()).thenReturn(configurationMap);
        when(controllerFactory.createConfigurationController()).thenReturn(configurationController);

        extensionController = mock(ExtensionController.class);
        when(extensionController.getValueReplacerPlugins()).thenReturn(plugins);
        when(controllerFactory.createExtensionController()).thenReturn(extensionController);

        factoryOverride = StaticOverride.install(ControllerFactory.class, "factory", controllerFactory);
        replacer = new TemplateValueReplacer();
    }

    @After
    public void tearDown() {
        factoryOverride.close();
    }

    @Test
    public void resolvesPluginEntry() {
        addPlugin("secrets", Collections.singletonMap("secret", "s3cr3t"));

        assertEquals("pw=s3cr3t", replacer.replaceValues("pw=${secret}", CHANNEL_ID, "channel"));
    }

    @Test
    public void resolvesMethodOnPluginObject() {
        addPlugin("lookup", Collections.singletonMap("lookup", new Lookup()));

        assertEquals("value-of-smtp", replacer.replaceValues("${lookup.get('smtp')}", CHANNEL_ID, "channel"));
    }

    @Test
    public void configurationMapDoesNotHidePluginEntry() {
        configurationMap.put("secret", "from-config-map");
        addPlugin("secrets", Collections.singletonMap("secret", "from-plugin"));

        assertEquals("from-plugin", replacer.replaceValues("${secret}", CHANNEL_ID, "channel"));
    }

    @Test
    public void channelMapOverridesPluginEntry() {
        addPlugin("secrets", Collections.singletonMap("secret", "from-plugin"));

        ConnectorMessage connectorMessage = new ConnectorMessage();
        connectorMessage.setChannelId(CHANNEL_ID);
        connectorMessage.setChannelName("channel");
        connectorMessage.getChannelMap().put("secret", "from-channel-map");

        assertEquals("from-channel-map", replacer.replaceValues("${secret}", connectorMessage));
    }

    @Test
    public void failingPluginDoesNotBreakReplacement() {
        ValueReplacerPlugin failing = mock(ValueReplacerPlugin.class);
        when(failing.getPluginPointName()).thenReturn("failing");
        when(failing.getReplacementContext()).thenThrow(new RuntimeException("boom"));
        plugins.put("failing", failing);
        addPlugin("secrets", Collections.singletonMap("secret", "s3cr3t"));

        assertEquals("s3cr3t", replacer.replaceValues("${secret}", CHANNEL_ID, "channel"));
    }

    @Test
    public void nullContextIsIgnored() {
        addPlugin("empty", null);

        assertEquals("${secret}", replacer.replaceValues("${secret}", CHANNEL_ID, "channel"));
    }

    @Test
    public void noExtensionControllerIsIgnored() {
        configurationMap.put("key", "value");
        when(ControllerFactory.getFactory().createExtensionController()).thenReturn(null);

        assertEquals("value", replacer.replaceValues("${key}", CHANNEL_ID, "channel"));
    }

    @Test
    public void pluginEntriesAreNotExposedThroughMapsTool() {
        addPlugin("secrets", Collections.singletonMap("secret", "s3cr3t"));

        assertEquals("$maps.get('secret')", replacer.replaceValues("$maps.get('secret')", CHANNEL_ID, "channel"));
    }

    private void addPlugin(String name, Map<String, Object> context) {
        ValueReplacerPlugin plugin = mock(ValueReplacerPlugin.class);
        when(plugin.getPluginPointName()).thenReturn(name);
        when(plugin.getReplacementContext()).thenReturn(context);
        plugins.put(name, plugin);
    }

    public static class Lookup {
        public String get(String id) {
            return "value-of-" + id;
        }
    }
}
