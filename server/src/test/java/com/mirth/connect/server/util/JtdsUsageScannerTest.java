// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine

package com.mirth.connect.server.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.BeforeClass;
import org.junit.Test;

import com.mirth.connect.client.core.Version;
import com.mirth.connect.connectors.jdbc.DatabaseDispatcherProperties;
import com.mirth.connect.connectors.jdbc.DatabaseReceiverProperties;
import com.mirth.connect.model.Channel;
import com.mirth.connect.model.Connector;
import com.mirth.connect.model.ServerConfiguration;
import com.mirth.connect.model.codetemplates.CodeTemplate;
import com.mirth.connect.model.codetemplates.CodeTemplateContextSet;
import com.mirth.connect.model.codetemplates.CodeTemplateLibrary;
import com.mirth.connect.model.codetemplates.CodeTemplateProperties.CodeTemplateType;
import com.mirth.connect.model.converters.ObjectXMLSerializer;
import com.mirth.connect.util.ConfigurationProperty;

public class JtdsUsageScannerTest {

    @BeforeClass
    public static void setup() throws Exception {
        try {
            ObjectXMLSerializer.getInstance().init(Version.getLatest().toString());
        } catch (Exception e) {
            // Already initialized by another test
        }
    }

    @Test
    public void scan_FindsEveryKindOfReference() {
        ServerConfiguration configuration = new ServerConfiguration();

        Channel reader = channel("1", "Reader");
        DatabaseReceiverProperties receiverProperties = new DatabaseReceiverProperties();
        receiverProperties.setDriver("net.sourceforge.jtds.jdbc.Driver");
        reader.getSourceConnector().setProperties(receiverProperties);

        Channel writer = channel("2", "Writer");
        DatabaseDispatcherProperties dispatcherProperties = new DatabaseDispatcherProperties();
        dispatcherProperties.setUrl("JDBC:JTDS:sqlserver://db/mirthdb");
        Connector destination = new Connector("To SQL Server");
        destination.setProperties(dispatcherProperties);
        writer.getDestinationConnectors().add(destination);

        Channel deployScript = channel("3", "Deploy");
        deployScript.setDeployScript("DatabaseConnectionFactory.createDatabaseConnection('net.sourceforge.jtds.jdbc.Driver', url, user, pass);");

        Channel clean = channel("4", "Clean");
        DatabaseReceiverProperties microsoft = new DatabaseReceiverProperties();
        microsoft.setDriver("com.microsoft.sqlserver.jdbc.SQLServerDriver");
        microsoft.setUrl("jdbc:sqlserver://db;databaseName=mirthdb");
        clean.getSourceConnector().setProperties(microsoft);

        configuration.setChannels(new ArrayList<Channel>(Arrays.asList(reader, writer, deployScript, clean)));

        CodeTemplateLibrary library = new CodeTemplateLibrary();
        library.setName("Database helpers");
        CodeTemplate template = new CodeTemplate("getConnection", CodeTemplateType.FUNCTION, CodeTemplateContextSet.getGlobalContextSet(), "return 'jdbc:jtds:sqlserver://db/x';");
        CodeTemplate cleanTemplate = new CodeTemplate("noop", CodeTemplateType.FUNCTION, CodeTemplateContextSet.getGlobalContextSet(), "return 1;");
        library.setCodeTemplates(new ArrayList<CodeTemplate>(Arrays.asList(template, cleanTemplate)));
        configuration.setCodeTemplateLibraries(new ArrayList<CodeTemplateLibrary>(Arrays.asList(library)));

        Map<String, String> globalScripts = new LinkedHashMap<String, String>();
        globalScripts.put("Deploy", "var driver = 'net.sourceforge.jtds.jdbc.Driver';");
        globalScripts.put("Undeploy", "return;");
        configuration.setGlobalScripts(globalScripts);

        Map<String, ConfigurationProperty> configurationMap = new LinkedHashMap<String, ConfigurationProperty>();
        configurationMap.put("db.url", new ConfigurationProperty("jdbc:jtds:sqlserver://db/mirthdb", null));
        configurationMap.put("other", new ConfigurationProperty("value", null));
        configurationMap.put("empty", null);
        configuration.setConfigurationMap(configurationMap);

        List<JtdsUsageScanner.Hit> hits = new JtdsUsageScanner().scan(configuration);

        List<String> descriptions = new ArrayList<String>();
        for (JtdsUsageScanner.Hit hit : hits) {
            descriptions.add(hit.toString());
        }
        assertEquals(descriptions.toString(), 6, hits.size());
        assertEquals("Channel \"Reader\" (1), source connector", descriptions.get(0));
        assertEquals("Channel \"Writer\" (2), destination \"To SQL Server\"", descriptions.get(1));
        assertEquals("Channel \"Deploy\" (3), deploy script", descriptions.get(2));
        assertTrue(descriptions.get(3), descriptions.get(3).startsWith("Code template \"getConnection\" (") && descriptions.get(3).endsWith("), library \"Database helpers\""));
        assertEquals("Global script \"Deploy\"", descriptions.get(4));
        assertEquals("Configuration map entry \"db.url\"", descriptions.get(5));
    }

    @Test
    public void scan_EmptyConfiguration() {
        assertEquals(0, new JtdsUsageScanner().scan(new ServerConfiguration()).size());

        // A channel from Channel(String) has no destination list
        ServerConfiguration configuration = new ServerConfiguration();
        configuration.setChannels(new ArrayList<Channel>(Arrays.asList(new Channel("5"))));
        assertEquals(0, new JtdsUsageScanner().scan(configuration).size());
    }

    private static Channel channel(String id, String name) {
        Channel channel = new Channel();
        channel.setId(id);
        channel.setName(name);
        channel.setSourceConnector(new Connector("Source"));
        return channel;
    }
}
