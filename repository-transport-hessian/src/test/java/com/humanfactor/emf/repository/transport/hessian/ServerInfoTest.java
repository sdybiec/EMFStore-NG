package com.humanfactor.emf.repository.transport.hessian;

import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** P1 (spec §4.3): the endpoint factory selects the right transport per protocol. */
class ServerInfoTest {

    private static ServerInfo server(Protocol p) {
        return new ServerInfo("prod", "vellum.corp", 8443, p, "main");
    }

    @Test void uriIsBuiltFromHostPortRepo() {
        assertEquals(URI.create("https://vellum.corp:8443/main"), server(Protocol.HTTPS).uri());
    }

    @Test void httpsProtocolYieldsHttpClient() throws Exception {
        assertInstanceOf(RepositoryHttpClient.class, server(Protocol.HTTPS).endpoint(SSLContext.getDefault()));
    }

    /**
     * The Hessian protocol resolves through the {@code RemoteEndpointProvider} SPI to the RPC-dialect client —
     * the one the servlet {@code JettyHessianServer} mounts speaks. Type only, here: that this endpoint actually
     * reaches a launched node's Hessian port (right path, supplied TLS) is proved over the wire in the
     * integration tier's {@code HessianEndpointSpiTest}, since nothing about a constructed proxy shows it.
     */
    @Test void hessianProtocolYieldsTheRpcDialectClient() {
        assertInstanceOf(HessianRpcClient.class, server(Protocol.HESSIAN).endpoint());
    }

    @Test void inProcessCannotBeBuiltFromServerInfo() {
        assertThrows(UnsupportedOperationException.class, () -> server(Protocol.IN_PROCESS).endpoint());
    }

    @Test void refCarriesTheServerId() {
        assertEquals(new ServerRef("prod"), server(Protocol.HTTPS).ref());
    }
}
