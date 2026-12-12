//go:build android && cgo

// This file is added to the pinned libbox package by scripts/build-libbox.sh.
package libbox

/*
#define _GNU_SOURCE
#include <link.h>
#include <malloc.h>
#include <stdint.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

// Only consider this module. In particular, never discard the loader's writable
// data or RELRO relocations, even if the latter are now mapped read-only.
static int trim_box_pages(struct dl_phdr_info *info, size_t size, void *unused) {
    const char *name = info->dlpi_name;
    if (!name || name[0] != '/') return 0;
    const char *leaf = strrchr(name, '/');
    if (!leaf || strcmp(leaf, "/libbox.so") != 0) return 0;
    const uintptr_t base = info->dlpi_addr;
    const uintptr_t here = (uintptr_t)&trim_box_pages;
    int own = 0;
    for (size_t i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr) *seg = &info->dlpi_phdr[i];
        if (seg->p_type == PT_LOAD && (seg->p_flags & PF_X) &&
            here - (base + seg->p_vaddr) < seg->p_memsz) {
            own = 1;
            break;
        }
    }
    if (!own) return 0;
    const uintptr_t page = (uintptr_t)getpagesize();
    for (size_t i = 0; i < info->dlpi_phnum; i++) {
        const ElfW(Phdr) *seg = &info->dlpi_phdr[i];
        if (seg->p_type != PT_LOAD) continue;
        if (seg->p_flags != PF_R && seg->p_flags != (PF_R | PF_X)) continue;
        // Only immutable file-backed pages, including cold initialization code.
        // Keep ELF headers, partial pages and the executing page. No unmapping
        // or permission changes; hot pages automatically fault back on access.
        uintptr_t start = base + seg->p_vaddr;
        uintptr_t end = (start + seg->p_filesz) & ~(page - 1);
        start = (start + page - 1) & ~(page - 1);
        if (start == base) start += page;
        if (here >= start && here < end) {
            const uintptr_t current = here & ~(page - 1);
            if (current > start) madvise((void *)start, current - start, MADV_DONTNEED);
            start = current + page;
        }
        if (end > start) madvise((void *)start, end - start, MADV_DONTNEED);
    }
    return 1;
}

static void trim_box(void) {
    mallopt(M_PURGE, 0);
    dl_iterate_phdr(trim_box_pages, NULL);
}
*/
import "C"

import "runtime/debug"

// TransferredBytes samples live and closed connections without starting a
// streaming status subscriber or waking the UI process.
func (s *CommandServer) TransferredBytes() int64 {
	instance := s.Instance()
	if instance == nil || instance.TrafficManager() == nil {
		return -1
	}
	up, down := instance.TrafficManager().Total()
	return up + down
}

// TrimIdleMemory runs once after the UI has stayed detached, never per packet.
// Live Go allocations remain reachable. The kernel can fault metadata back in.
func TrimIdleMemory() {
	debug.FreeOSMemory()
	C.trim_box()
}
