# Match the client runtime's glibc (Debian bookworm, arm64).
FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev && rm -rf /var/lib/apt/lists/*
COPY memento-execmod.c /src/
RUN mkdir /out && cc -std=gnu11 -O2 -Wall -Wextra -Werror -shared -fPIC /src/memento-execmod.c -ldl -o /out/libmemento-execmod.so
