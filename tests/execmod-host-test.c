/*
 * Wine's PE mapping sequence in miniature, for scripts/check-execmod.sh:
 * map a code file private and writable page by page, zero the tail of the
 * header page (copy on write), make the header read-only, then add PROT_EXEC
 * to the code page and call it. Prints "exec ok <mapping>" (file or
 * anonymous) or "exec denied <error>".
 */
#define _GNU_SOURCE
#include <errno.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

static const unsigned char code[] = {
#if defined(__x86_64__)
    0xb8, 0x2a, 0x00, 0x00, 0x00, 0xc3,             /* mov eax, 42; ret */
#elif defined(__aarch64__)
    0x40, 0x05, 0x80, 0x52, 0xc0, 0x03, 0x5f, 0xd6, /* mov w0, #42; ret */
#else
#error "unsupported architecture"
#endif
};

/* "file", "anonymous" or "shared file" for the mapping holding addr; "unknown" if absent. */
static const char *mapping(const void *addr)
{
    char line[4096], perms[8];
    uintptr_t low, high, at = (uintptr_t)addr;
    unsigned long long inode;
    const char *result = "unknown";
    FILE *maps = fopen("/proc/self/maps", "re");
    if (!maps) return result;
    while (fgets(line, sizeof(line), maps))
        if (sscanf(line, "%" SCNxPTR "-%" SCNxPTR " %7s %*s %*s %llu", &low, &high, perms, &inode) == 4 && low <= at && at < high) {
            result = !inode ? "anonymous" : perms[3] == 's' ? "shared file" : "file";
            break;
        }
    fclose(maps);
    return result;
}

/* A shared mapping that cannot be made executable must stay denied and shared. */
static int shared(long page)
{
    char path[] = "/tmp/execmod-shared-XXXXXX", *view;
    int fd = mkstemp(path);
    if (fd < 0 || unlink(path) || ftruncate(fd, page)) return perror("shared"), 2;
    view = mmap(NULL, (size_t)page, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (view == MAP_FAILED) return perror("map shared"), 2;
    view[0] = 'S';
    if (!mprotect(view, (size_t)page, PROT_READ | PROT_EXEC)) {
        printf("shared exec ok %s\n", mapping(view));
        return 0;
    }
    printf("shared exec denied %s, %s\n", strerror(errno), mapping(view));
    return 1;
}

int main(int argc, char **argv)
{
    long page = sysconf(_SC_PAGESIZE);
    char path[] = "/tmp/execmod-image-XXXXXX", *image, *view;
    int fd, i, (*call)(void);
    if (argc > 1 && !strcmp(argv[1], "shared")) return shared(page);
    fd = mkstemp(path);
    if (fd < 0 || unlink(path)) return perror("image"), 2;
    image = calloc(3, (size_t)page);
    memset(image, 'H', (size_t)page);
    memcpy(image + page, code, sizeof(code));
    memset(image + 2 * page, 'D', (size_t)page);
    if (write(fd, image, 3 * (size_t)page) != 3 * page) return perror("write"), 2;

    view = mmap(NULL, 3 * (size_t)page, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (view == MAP_FAILED) return perror("reserve"), 2;
    for (i = 0; i < 3; i++)
        if (mmap(view + i * page, (size_t)page, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_FIXED, fd, i * page) == MAP_FAILED)
            return perror("map"), 2;
    memset(view + 64, 0, (size_t)page - 64);
    if (mprotect(view, (size_t)page, PROT_READ)) return perror("header"), 2;
    if (mprotect(view + page, (size_t)page, PROT_READ | PROT_EXEC)) {
        printf("exec denied %s\n", strerror(errno));
        return 1;
    }
    call = (int (*)(void))(view + page);
    if (call() != 42 || view[0] != 'H' || view[64] || view[2 * page] != 'D') {
        puts("exec wrong result");
        return 2;
    }
    /* Errors other than a denied exec are unchanged. */
    if (mprotect(view + 3 * page + (64 << 20), (size_t)page, PROT_READ | PROT_EXEC) == 0 || errno == EACCES) {
        puts("exec unmapped range not rejected");
        return 2;
    }
    printf("exec ok %s\n", mapping(view + page));
    return 0;
}
