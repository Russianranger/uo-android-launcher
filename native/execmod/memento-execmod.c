/*
 * libmemento-execmod.so: lets Wine make PE code executable on Android.
 *
 * Android denies apps that target API 29 and later the SELinux "execmod"
 * permission. The kernel then refuses mprotect(PROT_EXEC) on a private file
 * mapping once any page of it has been copied on write. Wine maps each PE
 * image from its DLL file read-write, writes to it (the zeroed tail of the
 * header page, relocations, ARM64X fix-ups) and only then makes the code
 * sections executable. On a Pixel 9 Pro (Android 17) ntdll.dll could
 * therefore never run:
 *
 *   failed to set 60000020 protection on ...ntdll.dll section .text,
 *   noexec filesystem?
 *
 * Apps may make anonymous memory executable ("execmem", which every JIT
 * needs). When adding PROT_EXEC to a private mapping fails with EACCES, this
 * copies the range as the process currently sees it into anonymous memory,
 * applies the protection there and moves the copy over the range with one
 * mremap, so no thread ever sees the range unmapped. A private mapping's
 * contents belong to this process alone, so the copy is equivalent; shared
 * mappings are never replaced. Every other mprotect result is returned
 * unchanged, and the range is left untouched if any step fails.
 *
 * Wine can reach mprotect from signal handlers, so the fallback uses only
 * system calls: no stdio and no allocation.
 *
 * Loaded with LD_PRELOAD into the client runtime's processes.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/uio.h>
#include <unistd.h>

typedef int (*mprotect_fn)(void *, size_t, int);

static mprotect_fn next_mprotect;
static size_t page_size;
static int reported;

static void resolve(void)
{
    next_mprotect = (mprotect_fn)dlsym(RTLD_NEXT, "mprotect");
    page_size = (size_t)sysconf(_SC_PAGESIZE);
}

/* Resolve at load time, before any signal handler can reach mprotect. */
__attribute__((constructor)) static void memento_execmod_init(void)
{
    resolve();
}

static int parse_hex(const char **text, uintptr_t *value)
{
    int digits = 0;
    *value = 0;
    for (;; (*text)++, digits++) {
        char c = **text;
        if (c >= '0' && c <= '9') *value = *value * 16 + (uintptr_t)(c - '0');
        else if (c >= 'a' && c <= 'f') *value = *value * 16 + (uintptr_t)(c - 'a' + 10);
        else return digits > 0;
    }
}

/* 1 if every page of [start, end) is in a private mapping; 0 otherwise or if unknown. */
static int private_range(uintptr_t start, uintptr_t end)
{
    char chunk[4096], line[128];
    size_t used = 0;
    uintptr_t covered = start;
    int fd = open("/proc/self/maps", O_RDONLY | O_CLOEXEC), ok = 1;
    if (fd < 0) return 0;
    while (ok && covered < end) {
        ssize_t got = read(fd, chunk, sizeof(chunk));
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) break;
        for (ssize_t i = 0; i < got && ok && covered < end; i++) {
            const char *text = line;
            uintptr_t low, high;
            if (chunk[i] != '\n') {
                if (used < sizeof(line) - 1) line[used++] = chunk[i];
                continue;
            }
            line[used] = 0;
            used = 0;
            /* "low-high perms ...": only the range and the private/shared flag matter. */
            if (!parse_hex(&text, &low) || *text++ != '-' || !parse_hex(&text, &high) || *text++ != ' ' ||
                strnlen(text, 4) < 4)
                continue;
            if (high <= covered) continue;
            if (low > covered || text[3] != 'p') ok = 0;
            else covered = high;
        }
    }
    close(fd);
    return ok && covered >= end;
}

/* Copy [start, start + size) as this process currently sees it. */
static int copy_current(void *to, uintptr_t start, size_t size)
{
    struct iovec local = { to, size }, remote = { (void *)start, size };
    int fd = open("/proc/self/mem", O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        size_t done = 0;
        while (done < size) {
            ssize_t got = pread(fd, (char *)to + done, size - done, (off_t)(start + done));
            if (got < 0 && errno == EINTR) continue;
            if (got <= 0) break;
            done += (size_t)got;
        }
        close(fd);
        if (done == size) return 0;
    }
    /* Without /proc/self/mem, readable ranges (Wine's case) still copy. */
    return process_vm_readv(getpid(), &local, 1, &remote, 1, 0) == (ssize_t)size ? 0 : -1;
}

static void report(size_t size)
{
    static const char head[] = "memento-execmod: Android denied execmod; moved ";
    static const char tail[] = " KiB of code to anonymous memory\n";
    char line[sizeof(head) + 24 + sizeof(tail)], digits[24];
    size_t kib = size / 1024, count = 0, length = 0;
    if (__atomic_exchange_n(&reported, 1, __ATOMIC_ACQ_REL)) return;
    do digits[count++] = (char)('0' + kib % 10); while ((kib /= 10) && count < sizeof(digits));
    memcpy(line, head, sizeof(head) - 1);
    length = sizeof(head) - 1;
    while (count) line[length++] = digits[--count];
    memcpy(line + length, tail, sizeof(tail) - 1);
    length += sizeof(tail) - 1;
    (void)!write(STDERR_FILENO, line, length);
}

int mprotect(void *addr, size_t len, int prot)
{
    uintptr_t start = (uintptr_t)addr;
    size_t size;
    void *copy;
    int denied;

    if (!next_mprotect) resolve();  /* called before this library's constructor ran */
    if (!next_mprotect) {
        errno = ENOSYS;
        return -1;
    }
    if (next_mprotect(addr, len, prot) == 0) return 0;
    denied = errno;
    if (denied != EACCES || !(prot & PROT_EXEC) || !len || !page_size || (start & (page_size - 1)) ||
        len > SIZE_MAX - page_size)
        goto unchanged;
    size = (len + page_size - 1) & ~(page_size - 1);
    if (start > UINTPTR_MAX - size || !private_range(start, start + size)) goto unchanged;
    copy = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (copy == MAP_FAILED) goto unchanged;
    if (copy_current(copy, start, size)) goto discard;
    /* The kernel also synchronises instruction caches when exec is enabled. */
    __builtin___clear_cache((char *)copy, (char *)copy + size);
    if (next_mprotect(copy, size, prot) ||
        mremap(copy, size, size, MREMAP_MAYMOVE | MREMAP_FIXED, addr) == MAP_FAILED)
        goto discard;
    report(size);
    return 0;

discard:
    munmap(copy, size);
unchanged:
    errno = denied;
    return -1;
}
