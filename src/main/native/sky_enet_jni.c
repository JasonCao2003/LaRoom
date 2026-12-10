#include <jni.h>
#include <enet/enet.h>
#include <stdint.h>

static ENetHost *host_from(jlong handle) {
    return (ENetHost *)(intptr_t)handle;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    return enet_initialize() == 0 ? JNI_VERSION_1_8 : JNI_ERR;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    enet_deinitialize();
}

JNIEXPORT jlong JNICALL Java_com_laserver_laroom_transport_SkyEnetTransport_00024Native_open(
        JNIEnv *env, jclass type, jbyteArray ip, jint port, jint peers, jint channels, jint max_bytes) {
    (void)type;
    ENetAddress address = {0};
    address.type = ENET_ADDRESS_TYPE_IPV4;
    address.port = (enet_uint16)port;
    (*env)->GetByteArrayRegion(env, ip, 0, 4, (jbyte *)address.host.v4);
    if ((*env)->ExceptionCheck(env)) {
        return 0;
    }

    ENetHost *host = enet_host_create(address.type, &address, (size_t)peers, (size_t)channels, 0, 0);
    if (host != NULL) {
        host->checksum = enet_crc32;
        host->maximumPacketSize = (size_t)max_bytes;
    }
    return (jlong)(intptr_t)host;
}

JNIEXPORT jint JNICALL Java_com_laserver_laroom_transport_SkyEnetTransport_00024Native_port(
        JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    return host_from(handle)->address.port;
}

JNIEXPORT jbyteArray JNICALL Java_com_laserver_laroom_transport_SkyEnetTransport_00024Native_poll(
        JNIEnv *env, jclass type, jlong handle, jint timeout, jintArray output) {
    (void)type;
    ENetHost *host = host_from(handle);
    ENetEvent event = {0};
    int result = enet_host_service(host, &event, (enet_uint32)timeout);
    jint details[5] = {result};
    jbyteArray payload = NULL;
    if (result > 0) {
        details[0] = event.type;
        details[1] = (jint)(event.peer - host->peers);
        details[2] = event.channelID;
        details[4] = (jint)event.data;
        if (event.type == ENET_EVENT_TYPE_RECEIVE) {
            ENetPacket *packet = event.packet;
            details[3] = (packet->flags & ENET_PACKET_FLAG_RELIABLE) != 0;
            payload = (*env)->NewByteArray(env, (jsize)packet->dataLength);
            if (payload != NULL && packet->dataLength > 0) {
                (*env)->SetByteArrayRegion(env, payload, 0, (jsize)packet->dataLength, (const jbyte *)packet->data);
            }
            enet_packet_destroy(packet);
        }
    }
    if (!(*env)->ExceptionCheck(env)) {
        (*env)->SetIntArrayRegion(env, output, 0, 5, details);
    }
    return payload;
}

JNIEXPORT jboolean JNICALL Java_com_laserver_laroom_transport_SkyEnetTransport_00024Native_send(
        JNIEnv *env, jclass type, jlong handle, jint peer, jint channel, jbyteArray payload, jboolean reliable) {
    (void)type;
    ENetHost *host = host_from(handle);
    ENetPeer *target = &host->peers[peer];
    if (target->state != ENET_PEER_STATE_CONNECTED || (size_t)channel >= target->channelCount) {
        return JNI_FALSE;
    }

    jsize length = (*env)->GetArrayLength(env, payload);
    jbyte *bytes = length > 0 ? (*env)->GetByteArrayElements(env, payload, NULL) : NULL;
    if (length > 0 && bytes == NULL) {
        return JNI_FALSE;
    }
    ENetPacket *packet = enet_packet_create(bytes, (size_t)length, reliable ? ENET_PACKET_FLAG_RELIABLE : 0);
    if (bytes != NULL) {
        (*env)->ReleaseByteArrayElements(env, payload, bytes, JNI_ABORT);
    }
    if (packet == NULL) {
        return JNI_FALSE;
    }
    if (enet_peer_send(target, (enet_uint8)channel, packet) != 0) {
        enet_packet_destroy(packet);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_laserver_laroom_transport_SkyEnetTransport_00024Native_disconnect(
        JNIEnv *env, jclass type, jlong handle, jint peer, jint data) {
    (void)env;
    (void)type;
    enet_peer_disconnect(&host_from(handle)->peers[peer], (enet_uint32)data);
}

JNIEXPORT void JNICALL Java_com_laserver_laroom_transport_SkyEnetTransport_00024Native_close(
        JNIEnv *env, jclass type, jlong handle) {
    (void)env;
    (void)type;
    enet_host_destroy(host_from(handle));
}
