package com.juanpablo.evermail.service;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.function.BiFunction;

/** Delegates TLS/trust/hostname handling to the JDK; only bounds decrypted IMAP input. */
final class BoundedImapSocketFactory extends SSLSocketFactory {
    private final SSLSocketFactory delegate = (SSLSocketFactory) SSLSocketFactory.getDefault();
    private Socket wrap(Socket socket) throws IOException { return new GuardedSocket((SSLSocket) socket); }
    public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
    public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }
    public Socket createSocket() throws IOException { return wrap(delegate.createSocket()); }
    public Socket createSocket(Socket s, String h, int p, boolean close) throws IOException { return wrap(delegate.createSocket(s,h,p,close)); }
    public Socket createSocket(String h, int p) throws IOException { return wrap(delegate.createSocket(h,p)); }
    public Socket createSocket(String h, int p, InetAddress local, int lp) throws IOException { return wrap(delegate.createSocket(h,p,local,lp)); }
    public Socket createSocket(InetAddress h, int p) throws IOException { return wrap(delegate.createSocket(h,p)); }
    public Socket createSocket(InetAddress h, int p, InetAddress local, int lp) throws IOException { return wrap(delegate.createSocket(h,p,local,lp)); }

    private static final class GuardedSocket extends SSLSocket {
        private final SSLSocket socket;
        private InputStream input;
        GuardedSocket(SSLSocket socket) { this.socket = socket; }
        @Override public synchronized InputStream getInputStream() throws IOException {
            if (input == null) input = new BoundedImapInput(socket.getInputStream());
            return input;
        }
        @Override public OutputStream getOutputStream() throws IOException { return socket.getOutputStream(); }
        @Override public void connect(SocketAddress endpoint) throws IOException { socket.connect(endpoint); }
        @Override public void connect(SocketAddress endpoint, int timeout) throws IOException { socket.connect(endpoint,timeout); }
        @Override public void bind(SocketAddress endpoint) throws IOException { socket.bind(endpoint); }
        @Override public void close() throws IOException { socket.close(); }
        @Override public void shutdownInput() throws IOException { socket.shutdownInput(); }
        @Override public void shutdownOutput() throws IOException { socket.shutdownOutput(); }
        @Override public boolean isConnected() { return socket.isConnected(); }
        @Override public boolean isBound() { return socket.isBound(); }
        @Override public boolean isClosed() { return socket.isClosed(); }
        @Override public boolean isInputShutdown() { return socket.isInputShutdown(); }
        @Override public boolean isOutputShutdown() { return socket.isOutputShutdown(); }
        @Override public InetAddress getInetAddress() { return socket.getInetAddress(); }
        @Override public InetAddress getLocalAddress() { return socket.getLocalAddress(); }
        @Override public int getPort() { return socket.getPort(); }
        @Override public int getLocalPort() { return socket.getLocalPort(); }
        @Override public SocketAddress getRemoteSocketAddress() { return socket.getRemoteSocketAddress(); }
        @Override public SocketAddress getLocalSocketAddress() { return socket.getLocalSocketAddress(); }
        @Override public SocketChannel getChannel() { return socket.getChannel(); }
        @Override public void setSoTimeout(int timeout) throws SocketException { socket.setSoTimeout(timeout); }
        @Override public int getSoTimeout() throws SocketException { return socket.getSoTimeout(); }
        @Override public void setTcpNoDelay(boolean value) throws SocketException { socket.setTcpNoDelay(value); }
        @Override public boolean getTcpNoDelay() throws SocketException { return socket.getTcpNoDelay(); }
        @Override public void setKeepAlive(boolean value) throws SocketException { socket.setKeepAlive(value); }
        @Override public boolean getKeepAlive() throws SocketException { return socket.getKeepAlive(); }
        @Override public void setReceiveBufferSize(int value) throws SocketException { socket.setReceiveBufferSize(value); }
        @Override public int getReceiveBufferSize() throws SocketException { return socket.getReceiveBufferSize(); }
        @Override public void setSendBufferSize(int value) throws SocketException { socket.setSendBufferSize(value); }
        @Override public int getSendBufferSize() throws SocketException { return socket.getSendBufferSize(); }
        @Override public void setReuseAddress(boolean value) throws SocketException { socket.setReuseAddress(value); }
        @Override public boolean getReuseAddress() throws SocketException { return socket.getReuseAddress(); }
        @Override public void setSoLinger(boolean on, int value) throws SocketException { socket.setSoLinger(on,value); }
        @Override public int getSoLinger() throws SocketException { return socket.getSoLinger(); }
        @Override public void setTrafficClass(int value) throws SocketException { socket.setTrafficClass(value); }
        @Override public int getTrafficClass() throws SocketException { return socket.getTrafficClass(); }
        @Override public String[] getSupportedCipherSuites() { return socket.getSupportedCipherSuites(); }
        @Override public String[] getEnabledCipherSuites() { return socket.getEnabledCipherSuites(); }
        @Override public void setEnabledCipherSuites(String[] values) { socket.setEnabledCipherSuites(values); }
        @Override public String[] getSupportedProtocols() { return socket.getSupportedProtocols(); }
        @Override public String[] getEnabledProtocols() { return socket.getEnabledProtocols(); }
        @Override public void setEnabledProtocols(String[] values) { socket.setEnabledProtocols(values); }
        @Override public SSLSession getSession() { return socket.getSession(); }
        @Override public SSLSession getHandshakeSession() { return socket.getHandshakeSession(); }
        @Override public void addHandshakeCompletedListener(HandshakeCompletedListener listener) { socket.addHandshakeCompletedListener(listener); }
        @Override public void removeHandshakeCompletedListener(HandshakeCompletedListener listener) { socket.removeHandshakeCompletedListener(listener); }
        @Override public void startHandshake() throws IOException { socket.startHandshake(); }
        @Override public void setUseClientMode(boolean value) { socket.setUseClientMode(value); }
        @Override public boolean getUseClientMode() { return socket.getUseClientMode(); }
        @Override public void setNeedClientAuth(boolean value) { socket.setNeedClientAuth(value); }
        @Override public boolean getNeedClientAuth() { return socket.getNeedClientAuth(); }
        @Override public void setWantClientAuth(boolean value) { socket.setWantClientAuth(value); }
        @Override public boolean getWantClientAuth() { return socket.getWantClientAuth(); }
        @Override public void setEnableSessionCreation(boolean value) { socket.setEnableSessionCreation(value); }
        @Override public boolean getEnableSessionCreation() { return socket.getEnableSessionCreation(); }
        @Override public SSLParameters getSSLParameters() { return socket.getSSLParameters(); }
        @Override public void setSSLParameters(SSLParameters parameters) { socket.setSSLParameters(parameters); }
        @Override public String getApplicationProtocol() { return socket.getApplicationProtocol(); }
        @Override public String getHandshakeApplicationProtocol() { return socket.getHandshakeApplicationProtocol(); }
        @Override public void setHandshakeApplicationProtocolSelector(BiFunction<SSLSocket,List<String>,String> selector) { socket.setHandshakeApplicationProtocolSelector(selector); }
        @Override public BiFunction<SSLSocket,List<String>,String> getHandshakeApplicationProtocolSelector() { return socket.getHandshakeApplicationProtocolSelector(); }
    }
}
