#include <cstdio>
#include <cstring>
#include <string>
#include <dlfcn.h>

int g_MelonInstanceId = 0; // 0 = P1, 1 = P2
extern "C" __attribute__((visibility("default")))
void melonds_set_instance_id(int id) {
    g_MelonInstanceId = id;
}


#if defined(_WIN32) && !defined(_XBOX)
#include <winsock2.h>
#include <windows.h>
#include <ws2tcpip.h>
#define socket_t    SOCKET
#define sockaddr_t  SOCKADDR
#define pcap_dev_name description
#else
#include <unistd.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include <netinet/in.h>
#define socket_t    int
#define sockaddr_t  struct sockaddr
#define closesocket close
#define pcap_dev_name name
#endif

#if defined(__HAIKU__)
#include <sys/select.h>
#endif

#ifdef HAVE_PCAP
#include "libui_sdl/LAN_PCap.h"
#include "libui_sdl/LAN_Socket.h"
#endif

#ifdef HAVE_LIBNX
#include <switch/services/bsd.h>
#endif

#ifndef HAVE_WIFI
#define SO_REUSEADDR 0
#define SO_BROADCAST 0
#define socket(domain, type, protocol) NULL
#define bind_socket(sockfd, addr, addrlen) -1
#define setsockopt(sockfd, level, optname, optval, optlen) -1
#define sendto(sockfd, buf, len, flags, dest_addr, addrlen) 0
#define recvfrom(sockfd, buf, len, flags, src_addr, addrlen) 0
#else
#define bind_socket(sockfd, addr, addrlen) bind(sockfd, addr, addrlen)
#endif

#ifdef HAVE_THREADS
#include <stdlib.h>

#include <rthreads/rthreads.h>
#include <rthreads/rsemaphore.h>
#endif

#include <streams/file_stream.h>
#include <streams/file_stream_transforms.h>
#include <retro_timers.h>

#include "types.h"
#include "utils.h"
#include "Platform.h"

extern char retro_base_directory[4096];

#ifndef INVALID_SOCKET
#define INVALID_SOCKET  (socket_t)-1
#endif

#define NIFI_VER 1

socket_t MPSocket;
sockaddr_t MPSendAddr;
u8 PacketBuffer[2048];

namespace Platform
{
    FILE* OpenFile(const char* path, const char* mode, bool mustexist)
    {
    FILE* ret;

    if (mustexist)
    {
        ret = fopen(path, "rb");
        if (ret) fclose(ret);
        ret = fopen(path, mode);
    }
    else
        ret = fopen(path, mode);

    return ret;
}

   FILE* OpenLocalFile(const char* path, const char* mode)
   {
      std::string fullpath = std::string(retro_base_directory) + std::string(1, PLATFORM_DIR_SEPERATOR) + std::string(path);
      FILE* f = OpenFile(fullpath.c_str(), mode, true);
      return f;
   }

   FILE* OpenDataFile(const char* path)
   {
      return OpenLocalFile(path, "rb");
   }

   void StopEmu()
   {
       return;
   }

   void Semaphore_Reset(Semaphore *sema)
   {
   #ifdef HAVE_THREADS
      while (ssem_get((ssem_t*)sema) > 0) {
        ssem_trywait((ssem_t*)sema);
      }
   #endif
   }

   void Semaphore_Post(Semaphore *sema, int count)
   {
   #ifdef HAVE_THREADS
       for (int i = 0; i < count; i++)
      {
         ssem_signal((ssem_t*)sema);
      }
   #endif
   }

   void Semaphore_Wait(Semaphore *sema)
   {
   #ifdef HAVE_THREADS
      ssem_wait((ssem_t*)sema);
   #endif
   }

   void Semaphore_Free(Semaphore *sema)
   {
   #ifdef HAVE_THREADS
      ssem_t *sem = (ssem_t*)sema;
      if (sem)
         ssem_free(sem);
   #endif
   }

   Semaphore *Semaphore_Create()
   {
   #ifdef HAVE_THREADS
      ssem_t *sem = ssem_new(0);
      if (sem)
         return (Semaphore*)sem;
   #endif
      return NULL;
   }

   Mutex* Mutex_Create()
   {
   #ifdef HAVE_THREADS
      return (Mutex*)slock_new();
   #endif
      return NULL;
   }

   void Mutex_Free(Mutex* mutex)
   {
   #ifdef HAVE_THREADS
      slock_free((slock_t*)mutex);
   #endif
   }

   void Mutex_Lock(Mutex* mutex)
   {
   #ifdef HAVE_THREADS
      slock_lock((slock_t*)mutex);
   #endif
   }

   void Mutex_Unlock(Mutex* mutex)
   {
   #ifdef HAVE_THREADS
      slock_unlock((slock_t*)mutex);
   #endif
   }

   bool Mutex_TryLock(Mutex* mutex)
   {
   #ifdef HAVE_THREADS
      slock_try_lock((slock_t*)mutex);
   #endif
      return true;
   }

   void Thread_Free(Thread *thread)
   {
   #if HAVE_THREADS
      sthread_detach((sthread_t*)thread);
   #endif
   }

   struct ThreadData
   {
      std::function<void()> fn;
   };

   void function_trampoline(void* param) {
      ThreadData* data = (ThreadData*)param;
      data->fn();
      delete data;
   }

   Thread *Thread_Create(std::function<void()> func)
   {
   #if HAVE_THREADS
      return (Thread*) sthread_create(function_trampoline, new ThreadData{func});
   #endif
   }

   void Thread_Wait(Thread *thread)
   {
   #if HAVE_THREADS
      sthread_join((sthread_t*)thread);
   #endif
   }


   typedef int (*sf_mp_send_fn)(int instance_id, const uint8_t* data, int len);
   typedef int (*sf_mp_recv_fn)(int instance_id, uint8_t* data, int wait_us);
   typedef void (*sf_mp_sync_slice_fn)();
   typedef void (*sf_mp_update_state_fn)(int instance_id, bool rx_active, uint16_t aid_mask, bool reply_armed);
   typedef bool (*sf_mp_can_reply_fn)(int instance_id, uint16_t client_mask);
   typedef bool (*sf_mp_has_packets_fn)(int instance_id);
   typedef bool (*sf_mp_is_link_active_fn)();

   static sf_mp_send_fn s_sendFn = nullptr;
   static sf_mp_recv_fn s_recvFn = nullptr;
   static sf_mp_sync_slice_fn s_syncSliceFn = nullptr;
   static sf_mp_update_state_fn s_updateStateFn = nullptr;
   static sf_mp_can_reply_fn s_canReplyFn = nullptr;
   static sf_mp_has_packets_fn s_hasPacketsFn = nullptr;
   static sf_mp_is_link_active_fn s_isLinkActiveFn = nullptr;
   static bool s_bridgeConnected = false;

   extern "C" {
   __attribute__((visibility("default")))
   void melonds_set_mp_bridge(sf_mp_send_fn sendFn, sf_mp_recv_fn recvFn, sf_mp_sync_slice_fn syncFn,
                              sf_mp_update_state_fn updateFn = nullptr,
                              sf_mp_can_reply_fn canReplyFn = nullptr,
                              sf_mp_has_packets_fn hasPacketsFn = nullptr,
                              sf_mp_is_link_active_fn isLinkActiveFn = nullptr)
   {
      s_sendFn = sendFn;
      s_recvFn = recvFn;
      s_syncSliceFn = syncFn;
      s_updateStateFn = updateFn;
      s_canReplyFn = canReplyFn;
      s_hasPacketsFn = hasPacketsFn;
      s_isLinkActiveFn = isLinkActiveFn;
      s_bridgeConnected = (sendFn != nullptr && recvFn != nullptr);
   }
   }

   bool MP_Init()
   {
      return s_bridgeConnected;
   }

   void MP_DeInit()
   {
   }

   bool MP_IsLinkActive()
   {
      // ZERO dlsym calls! Direct function pointer or fallback flag
      if (s_isLinkActiveFn) return s_isLinkActiveFn();
      return s_bridgeConnected;
   }

   void MP_SyncSlice()
   {
      if (s_syncSliceFn) s_syncSliceFn();
   }

   void MP_SyncVBlank()
   {
      // No-op
   }

   void MP_UpdateWifiState(bool rx_active, u16 aid_mask, bool reply_armed)
   {
      if (s_updateStateFn) s_updateStateFn(g_MelonInstanceId, rx_active, aid_mask, reply_armed);
   }

   bool MP_CanPeerReply(u16 client_mask)
   {
      return s_canReplyFn ? s_canReplyFn(g_MelonInstanceId, client_mask) : false;
   }

   bool MP_HasPendingPackets()
   {
      return s_hasPacketsFn ? s_hasPacketsFn(g_MelonInstanceId) : false;
   }

   int MP_GetProfile()
   {
      return 1;
   }

   int MP_SendPacket(u8* data, int len)
   {
      return s_sendFn ? s_sendFn(g_MelonInstanceId, data, len) : 0;
   }

   int MP_RecvPacket(u8* data, bool block)
   {
      return s_recvFn ? s_recvFn(g_MelonInstanceId, data, 0) : 0;
   }

   bool LAN_Init()
   {
#ifdef HAVE_PCAP
    if (Config::DirectLAN)
    {
        if (!LAN_PCap::Init(true))
            return false;
    }
    else
    {
        if (!LAN_Socket::Init())
            return false;
    }

    return true;
#else
   return false;
#endif
   }

   void LAN_DeInit()
   {
      // checkme. blarg
      //if (Config::DirectLAN)
      //    LAN_PCap::DeInit();
      //else
      //    LAN_Socket::DeInit();
#ifdef HAVE_PCAP
      LAN_PCap::DeInit();
      LAN_Socket::DeInit();
#endif
   }

   int LAN_SendPacket(u8* data, int len)
   {
#ifdef HAVE_PCAP
      if (Config::DirectLAN)
         return LAN_PCap::SendPacket(data, len);
      else
         return LAN_Socket::SendPacket(data, len);
#else
      return 0;
#endif
   }

   int LAN_RecvPacket(u8* data)
   {
#ifdef HAVE_PCAP
      if (Config::DirectLAN)
         return LAN_PCap::RecvPacket(data);
      else
         return LAN_Socket::RecvPacket(data);
#else
      return 0;
#endif
   }

#ifdef HAVE_OPENGL
   void* GL_GetProcAddress(const char* proc)
   {
      return (void*)nullptr;
   }
#endif

   void Sleep(u64 usecs)
   {
      retro_sleep(usecs / 1000);
   }
};
