# Protocol v2: Opus

Android and desktop offer v2 via X-PTT-Protocol: 2, using the existing v1 URL so
old or embedded relays can respond in PCM. The welcome acknowledges v2.
The external relay chooses Opus per talk burst only if all peers support v2;
otherwise it chooses PCM. Late legacy listeners skip the ongoing Opus burst.
The codec uses 16 kHz mono, 24 kbps VBR, VOIP, 40 ms frames, DTX off.
The JVM implementation uses Concentus (Maven Central), with separate encoder and
decoder state per socket, reset at burst boundaries. RX is decoded before the
controller or Multi-RX sees it, preserving PCM queues, VOX and WAV history.
iOS and embedded relay remain v1-compatible. See the server protocol document.
Deploy the server first, then upgrade clients. Older clients remain usable.
