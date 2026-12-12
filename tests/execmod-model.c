/*
 * CI model of Android's SELinux "execmod" denial (never shipped).
 *
 * The kernel (selinux_file_mprotect) refuses to add PROT_EXEC to a private
 * file mapping whose VMA has an anon_vma, which it gains when any page of it
 * is copied on write and keeps across splits. Android grants execmod only to
 * apps that target API 28 or lower; UO Memento Mobile targets 35. User space
 * cannot see a VMA's anon_vma, so this model denies adding PROT_EXEC to any
 * private file mapping that is writable or already holds anonymous pages.
 * That is slightly stricter than the kernel, which allows a writable private
 * mapping that was never written. Anonymous memory and shared mappings are
 * unaffected, as on the device ("execmem" and file "execute" are allowed).
 *
 * Loaded with LD_PRELOAD after libmemento-execmod.so, so the fallback's own
 * calls pass through this model before reaching the kernel.
 *
 * EXECMOD_MODEL_SHARED=1 also denies shared file mappings (like a noexec
 * mount), to check that the fallback never replaces a shared mapping.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

typedef int (*mprotect_fn)(void *, size_t, int);
static mprotect_fn next_mprotect;
static size_t page_size;
static int deny_shared;

__attribute__((constructor)) static void execmod_model_init(void)
{
    next_mprotect = (mprotect_fn)dlsym(RTLD_NEXT, "mprotect");
    page_size = (size_t)sysconf(_SC_PAGESIZE);
    deny_shared = getenv("EXECMOD_MODEL_SHARED") && !strcmp(getenv("EXECMOD_MODEL_SHARED"), "1");
}

/* 1 if [start, end) overlaps a non-executable private file mapping that is writable
 * or holds copied-on-write pages; 0 if not; -1 if smaps cannot be read. */
static int denied_range(uintptr_t start, uintptr_t end)
{
    char line[4096], perms[8];
    uintptr_t low, high;
    unsigned long long offset, inode;
    unsigned int major, minor;
    int candidate = 0, verdict = 0, fields;
    FILE *smaps = fopen("/proc/self/smaps", "re");
    if (!smaps) return -1;
    while (!verdict && fgets(line, sizeof(line), smaps)) {
        fields = sscanf(line, "%" SCNxPTR "-%" SCNxPTR " %7s %llx %x:%x %llu", &low, &high, perms, &offset, &major, &minor, &inode);
        if (fields == 7) {
            candidate = low < end && start < high && inode && perms[2] != 'x' &&
                        (perms[3] == 'p' || (deny_shared && perms[3] == 's'));
            if (candidate && (perms[1] == 'w' || perms[3] == 's')) verdict = 1;
            continue;
        }
        if (candidate && !strncmp(line, "Anonymous:", 10)) {
            unsigned long long kib = 0;
            sscanf(line + 10, "%llu", &kib);
            if (kib) verdict = 1;
        }
    }
    fclose(smaps);
    return verdict;
}

int mprotect(void *addr, size_t len, int prot)
{
    if (!next_mprotect) {
        errno = ENOSYS;
        return -1;
    }
    if ((prot & PROT_EXEC) && len) {
        uintptr_t start = (uintptr_t)addr;
        size_t size = page_size ? (len + page_size - 1) & ~(page_size - 1) : len;
        if (denied_range(start, start + size) == 1) {
            errno = EACCES;
            return -1;
        }
    }
    return next_mprotect(addr, len, prot);
}
