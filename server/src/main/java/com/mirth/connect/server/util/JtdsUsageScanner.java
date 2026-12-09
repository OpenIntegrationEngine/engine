// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.mirth.connect.model.Channel;
import com.mirth.connect.model.Connector;
import com.mirth.connect.model.ServerConfiguration;
import com.mirth.connect.model.codetemplates.CodeTemplate;
import com.mirth.connect.model.codetemplates.CodeTemplateLibrary;
import com.mirth.connect.model.converters.ObjectXMLSerializer;
import com.mirth.connect.server.controllers.ConfigurationController;
import com.mirth.connect.server.controllers.ControllerFactory;
import com.mirth.connect.util.ConfigurationProperty;

/**
 * Finds configuration that still refers to the jTDS driver, which is no longer bundled as of
 * 4.8.0. It reads a {@link ServerConfiguration}, the same model a server configuration export
 * serializes, so it gives the same answers on every backing database, and the same answers as
 * searching an export from the old version.
 */
public class JtdsUsageScanner {

    /** Set by the 4.8.0 migrator; the next startup reports and clears it. */
    public static final String SCAN_PENDING_GROUP = "migration";
    public static final String SCAN_PENDING_NAME = "jtds.usage.scan.pending";

    private static final String[] MARKERS = { "net.sourceforge.jtds", "jdbc:jtds:" };

    private Logger logger = LogManager.getLogger(getClass());

    public static class Hit {
        private final String type;
        private final String id;
        private final String name;
        private final String location;

        public Hit(String type, String id, String name, String location) {
            this.type = type;
            this.id = id;
            this.name = name;
            this.location = location;
        }

        public String getType() {
            return type;
        }

        public String getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public String getLocation() {
            return location;
        }

        @Override
        public String toString() {
            StringBuilder builder = new StringBuilder(type);
            if (name != null) {
                builder.append(" \"").append(name).append('"');
            }
            if (id != null) {
                builder.append(" (").append(id).append(')');
            }
            if (location != null) {
                builder.append(", ").append(location);
            }
            return builder.toString();
        }
    }

    static boolean refersToJtds(String text) {
        if (text == null) {
            return false;
        }
        for (String marker : MARKERS) {
            if (StringUtils.containsIgnoreCase(text, marker)) {
                return true;
            }
        }
        return false;
    }

    public List<Hit> scan(ServerConfiguration configuration) {
        List<Hit> hits = new ArrayList<Hit>();

        if (CollectionUtils.isNotEmpty(configuration.getChannels())) {
            for (Channel channel : configuration.getChannels()) {
                scanChannel(channel, hits);
            }
        }

        if (CollectionUtils.isNotEmpty(configuration.getCodeTemplateLibraries())) {
            for (CodeTemplateLibrary library : configuration.getCodeTemplateLibraries()) {
                if (CollectionUtils.isNotEmpty(library.getCodeTemplates())) {
                    for (CodeTemplate codeTemplate : library.getCodeTemplates()) {
                        if (refersToJtds(codeTemplate.getCode())) {
                            hits.add(new Hit("Code template", codeTemplate.getId(), codeTemplate.getName(), "library \"" + library.getName() + "\""));
                        }
                    }
                }
            }
        }

        if (MapUtils.isNotEmpty(configuration.getGlobalScripts())) {
            for (Entry<String, String> script : configuration.getGlobalScripts().entrySet()) {
                if (refersToJtds(script.getValue())) {
                    hits.add(new Hit("Global script", null, script.getKey(), null));
                }
            }
        }

        Map<String, ConfigurationProperty> configurationMap = configuration.getConfigurationMap();
        if (MapUtils.isNotEmpty(configurationMap)) {
            for (Entry<String, ConfigurationProperty> property : configurationMap.entrySet()) {
                if (property.getValue() != null && refersToJtds(property.getValue().getValue())) {
                    hits.add(new Hit("Configuration map entry", null, property.getKey(), null));
                }
            }
        }

        return hits;
    }

    private void scanChannel(Channel channel, List<Hit> hits) {
        String[][] scripts = { { "deploy script", channel.getDeployScript() },
                { "undeploy script", channel.getUndeployScript() },
                { "preprocessor", channel.getPreprocessingScript() },
                { "postprocessor", channel.getPostprocessingScript() } };
        for (String[] script : scripts) {
            if (refersToJtds(script[1])) {
                hits.add(new Hit("Channel", channel.getId(), channel.getName(), script[0]));
            }
        }

        if (channel.getSourceConnector() != null) {
            scanConnector(channel, channel.getSourceConnector(), "source connector", hits);
        }
        if (channel.getDestinationConnectors() != null) {
            for (Connector destination : channel.getDestinationConnectors()) {
                scanConnector(channel, destination, "destination \"" + destination.getName() + "\"", hits);
            }
        }
    }

    /*
     * Serializing the connector covers its properties (driver, URL, JavaScript-mode scripts) and its
     * filter, transformer and response transformer, including step types from plugins.
     */
    private void scanConnector(Channel channel, Connector connector, String location, List<Hit> hits) {
        if (refersToJtds(ObjectXMLSerializer.getInstance().serialize(connector))) {
            hits.add(new Hit("Channel", channel.getId(), channel.getName(), location));
        }
    }

    /**
     * Runs the scan once after an upgrade to 4.8.0, logging what still refers to jTDS so admins
     * have a list before deploy errors start. Never throws: this is a report, not a gate.
     */
    public void reportIfPending() {
        ConfigurationController configurationController = ControllerFactory.getFactory().createConfigurationController();

        try {
            if (configurationController.getProperty(SCAN_PENDING_GROUP, SCAN_PENDING_NAME) == null) {
                return;
            }

            ServerConfiguration configuration = new ServerConfiguration();
            configuration.setChannels(ControllerFactory.getFactory().createChannelController().getChannels(null));
            configuration.setCodeTemplateLibraries(ControllerFactory.getFactory().createCodeTemplateController().getLibraries(null, true));
            configuration.setGlobalScripts(ControllerFactory.getFactory().createScriptController().getGlobalScripts());
            configuration.setConfigurationMap(configurationController.getConfigurationProperties());

            List<Hit> hits = scan(configuration);
            if (hits.isEmpty()) {
                logger.info("Checked for configuration that refers to the jTDS driver, which is no longer included: none found.");
            } else {
                StringBuilder message = new StringBuilder();
                message.append(hits.size()).append(" item(s) refer to the jTDS driver (net.sourceforge.jtds / jdbc:jtds:), which is no longer included with Open Integration Engine. Switch them to the Microsoft SQL Server driver, or add the jTDS jar as a library resource. ").append(JtdsSupport.seeDocs()).append(". This list is only logged once.");
                for (Hit hit : hits) {
                    message.append(System.lineSeparator()).append("    ").append(hit);
                }
                logger.warn(message.toString());
            }

            configurationController.removeProperty(SCAN_PENDING_GROUP, SCAN_PENDING_NAME);
        } catch (Exception e) {
            logger.warn("Unable to check for configuration that refers to the jTDS driver. " + JtdsSupport.seeDocs() + ".", e);
        }
    }
}
