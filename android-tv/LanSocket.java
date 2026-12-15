package org.aulama.lab.hdrprobe;
import android.content.Context;
import android.net.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import javax.net.ssl.*;

// The finite lab trial bootstraps public keys using the already paired ADB
// connection. Media goes directly over TLS. No discovery service, persistent
// keys, reusable token, cloud endpoint, or listening port on the receiver.
final class LanSocket {
    static SSLSocket open(Context c)throws Exception{
        byte[] addr=new byte[4];
        int port;
        X509Certificate trusted;
        File file=new File(c.getFilesDir(),"sender.bin");
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
            in.readFully(addr);
            port=in.readUnsignedShort();
            trusted=(X509Certificate)java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(in);
        }finally{file.delete();}
        trusted.checkValidity();
        InetAddress mac=InetAddress.getByAddress(addr);
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        Network net=cm.getActiveNetwork();
        NetworkCapabilities caps=cm.getNetworkCapabilities(net);
        LinkProperties props=cm.getLinkProperties(net);
        if(!mac.isSiteLocalAddress()||port<1024||props==null||caps==null||
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)||
                !(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)||caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)))
            throw new IOException("requires a local Wi-Fi or Ethernet network");
        boolean local=false;
        for(RouteInfo route:props.getRoutes()){
            if(!route.hasGateway()&&route.getDestination().getPrefixLength()>0&&route.matches(mac))local=true;
        }
        if(!local)throw new IOException("not a local peer");
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair=gen.generateKeyPair();
        KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null,null);store.setCertificateEntry("sender",trusted);
        TrustManagerFactory tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(store);
        SSLContext tls=SSLContext.getInstance("TLS");
        tls.init(null,tm.getTrustManagers(),null);
        Socket socket=net.getSocketFactory().createSocket();
        try{
            socket.connect(new InetSocketAddress(mac,port),4000);
            socket.setSoTimeout(7000);
            SSLSocket peer=(SSLSocket)tls.getSocketFactory().createSocket(socket,mac.getHostAddress(),port,true);
            peer.setEnabledProtocols(new String[]{"TLSv1.3"});
            SSLParameters params=peer.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");peer.setSSLParameters(params);
            peer.startHandshake();
            if(!Arrays.equals(trusted.getEncoded(),peer.getSession().getPeerCertificates()[0].getEncoded()))
                throw new SSLHandshakeException("sender mismatch");
            try(OutputStream out=c.openFileOutput("trial-pub.der",Context.MODE_PRIVATE)){
                out.write(pair.getPublic().getEncoded());
            }
            byte[] challenge=new byte[32];
            new DataInputStream(peer.getInputStream()).readFully(challenge);
            Signature signer=Signature.getInstance("SHA256withECDSA");
            signer.initSign(pair.getPrivate());signer.update(challenge);
            byte[] signed=signer.sign();
            DataOutputStream response=new DataOutputStream(peer.getOutputStream());
            response.writeShort(signed.length);response.write(signed);response.flush();
            if(peer.getInputStream().read()!=1)throw new IOException("receiver proof failed");
            Probe.log("localLink tls="+peer.getSession().getProtocol()+" transport="+
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)?"ethernet":"wifi")+" route=direct");
            return peer;
        }catch(Exception error){socket.close();throw error;}
    }
}
