FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev libvulkan-dev libxcb1-dev libxcb-shm0-dev libx11-dev && rm -rf /var/lib/apt/lists/*
COPY present.c turnip-present-probe.c /src/
# The layer links only libc: libxcb and libxcb-shm are opened at run time, so the
# Vulkan loader can always load it and an X11 problem only means pass-through.
RUN mkdir /out \
 && cc -std=gnu11 -shared -fPIC -O2 -Wall -Wextra -Werror -fvisibility=hidden -Wl,-Bsymbolic -Wl,-z,relro,-z,now \
      /src/present.c -ldl -pthread -o /out/libmemento-turnip-present.so \
 && cc -std=c11 -O2 -Wall -Wextra -Werror /src/turnip-present-probe.c -lvulkan -lxcb -o /out/turnip-present-probe \
 && cat /usr/share/doc/libvulkan-dev/copyright /usr/share/doc/libxcb1-dev/copyright > /out/turnip-present-notices.txt
