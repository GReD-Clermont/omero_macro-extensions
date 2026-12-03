/*
 *  Copyright (C) 2021-2026 GReD
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 * You should have received a copy of the GNU General Public License along with
 * this program; if not, write to the Free Software Foundation, Inc., 51 Franklin
 * Street, Fifth Floor, Boston, MA 02110-1301, USA.
 */

package fr.igred.ij.plugin;


import com.github.dockerjava.api.DockerClient;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.utility.TestcontainersConfiguration;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

import static java.util.logging.Logger.getLogger;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ExtendWith(TestResultLogger.class)
public abstract class IntegrationTest {

    /** Logger for logging messages. */
    protected static final Logger logger = getLogger(MethodHandles.lookup()
                                                                  .lookupClass()
                                                                  .getName());

    /** The hostname of the OMERO server. */
    protected static final String HOSTNAME;
    /** The port of the OMERO server. */
    protected static final int    PORT;
    /** The internal port for OMERO connections. */
    protected static final int    OMERO_PORT = 4064;

    /** The postgresql container. */
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    /** The OMERO container. */
    @SuppressWarnings("HardcodedFileSeparator")
    private static final GenericContainer<?> OMERO    = new GenericContainer<>("openmicroscopy/omero-server:latest");

    /** The initialization script for populating the OMERO server. */
    private static final String INIT_SCRIPT = "populate.sh";
    /** The path to the initialization script inside the container. */
    @SuppressWarnings("HardcodedFileSeparator")
    private static final String INIT_PATH   = "/tmp/" + INIT_SCRIPT;

    /** Flag to indicate whether to reuse the Docker containers across test runs. */
    private static final boolean REUSE = TestcontainersConfiguration.getInstance().environmentSupportsReuse();

    // Start and populate containers
    static {
        start();
        PORT = OMERO.getMappedPort(OMERO_PORT);
        HOSTNAME = OMERO.getHost();
        populate();
    }


    /**
     * Starts the Docker Compose environment and waits for the OMERO server to be ready.
     */
    private static void start() {
        String dbName = "omero";
        String dbUser = "omero";
        String dbPass = "omero";

        String postgresHost = "postgres";
        String omeroHost    = "omero";

        Network network;
        if (REUSE) {
            network = new ReusableNetwork();
        } else {
            network = Network.newNetwork();
        }

        //noinspection HardcodedFileSeparator
        String startupCheckCmd = "/opt/omero/server/OMERO.server/bin/omero admin status";

        logger.log(Level.INFO, "Starting Postgres container...");
        POSTGRES.withDatabaseName(dbName)
                .withNetwork(network)
                .withNetworkAliases(postgresHost)
                .withUsername(dbUser)
                .withPassword(dbPass)
                .withReuse(REUSE);
        POSTGRES.start();

        Integer postgresPort = POSTGRES.getMappedPort(5432);
        Testcontainers.exposeHostPorts(postgresPort);

        logger.log(Level.INFO, "Starting OMERO container...");
        OMERO.dependsOn(POSTGRES)
             .withNetwork(network)
             .withNetworkAliases(omeroHost)
             .withCopyFileToContainer(MountableFile.forClasspathResource(INIT_SCRIPT), INIT_PATH)
             .withEnv("CONFIG_omero_db_name", dbName)
             .withEnv("CONFIG_omero_db_user", dbUser)
             .withEnv("CONFIG_omero_db_pass", dbPass)
             .withEnv("CONFIG_omero_db_host", postgresHost)
             .withExposedPorts(OMERO_PORT)
             .waitingFor(Wait.forSuccessfulCommand(startupCheckCmd))
             .withReuse(REUSE);
        OMERO.start();
    }


    /**
     * Populates the OMERO server with test data.
     */
    private static void populate() {
        boolean populated = false;
        //noinspection HardcodedFileSeparator
        String witnessFile = "/tmp/.populated";
        try {
            var initCheck = OMERO.execInContainer("test", "-f", witnessFile);
            if (initCheck.getExitCode() == 0) {
                populated = true;
                logger.log(Level.CONFIG, "OMERO is already populated.");
            } else {
                logger.log(Level.INFO, "Populating OMERO...");
                var result = OMERO.execInContainer("sh", INIT_PATH);
                if (result.getExitCode() == 0) {
                    populated = true;
                    OMERO.execInContainer("touch", witnessFile);
                    logger.log(Level.INFO, "Initialization successful!");
                }
                logger.log(Level.CONFIG, "Stdout: {0}", result.getStdout());
            }
        } catch (IOException | InterruptedException e) {
            logger.log(Level.SEVERE, "Init command failed!", e);
        }
        assumeTrue(populated, "Initialization failed!");
    }


    /**
     * A network that can be reused across multiple test runs.
     */
    private static class ReusableNetwork implements Network {

        /** The ID of the Docker network. */
        private final String id;

        /** The name of the Docker network. */
        private final String name;


        /**
         * Creates a new reusable network with the default name.
         */
        ReusableNetwork() {
            this("omero-test-network");
        }


        /**
         * Creates a new reusable network with the given name.
         */
        ReusableNetwork(String name) {
            this.name = name;
            id        = findNetworkId().orElseGet(this::newNetwork);
        }


        /**
         * Gets the Docker client instance.
         *
         * @return The Docker client instance.
         */
        private static DockerClient getDockerClient() {
            return DockerClientFactory.instance().client();
        }


        /**
         * Checks if the given network matches the name and labels of interest.
         *
         * @param network The Docker network to check.
         *
         * @return true if the network matches the name and labels, false otherwise.
         */
        private boolean matches(com.github.dockerjava.api.model.Network network) {
            return network.getName().equals(name) &&
                   network.getLabels().equals(DockerClientFactory.DEFAULT_LABELS);
        }


        /**
         * Finds the ID of an existing Docker network with the given name.
         *
         * @return An Optional containing the network ID if found, or empty if not found.
         */
        private Optional<String> findNetworkId() {
            var client = getDockerClient();
            return client.listNetworksCmd()
                         .exec()
                         .stream()
                         .filter(this::matches)
                         .map(com.github.dockerjava.api.model.Network::getId)
                         .findFirst();
        }


        /**
         * Creates a new Docker network with the given name.
         *
         * @return The ID of the newly created network.
         */
        private String newNetwork() {
            var client = getDockerClient();
            return client.createNetworkCmd()
                         .withName(name)
                         .withCheckDuplicate(true)
                         .withLabels(DockerClientFactory.DEFAULT_LABELS)
                         .exec()
                         .getId();
        }


        @Override
        public String getId() {
            return id;
        }


        @Override
        public void close() {
            // Do not remove the network, as it is reused across test runs.
        }

    }

}
