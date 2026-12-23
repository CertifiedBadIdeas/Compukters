---
layout: default
title: Filesystem and machine lifetime
section: contributors
permalink: /ARCHITECTURE/persistence/
---

# Filesystem and machine lifetime

[← Architecture](../architecture.md)

* On this page
{:toc}

Object identity is the bits of Ref32, not a separately assigned UUID. A managed Ref32 contains its object-header
offset in the nonmoving VM heap; image/external references use their own domain payload. Identity stays stable while
an object is live, but a freed slot may be reused and another VM may produce the same bits. Logical hibernation preserves the heap, stack and live reference identities for that execution. Explicit reboot starts
a fresh execution. Identity hashCode/default toString must not be used as durable IDs outside the saved execution.
The persistent ComputerId below identifies a computer and its filesystem, not an individual Guest object.

## Persistent filesystem

The Rust runtime owns the guest filesystem and its persistence. Minecraft stores only a stable 128-bit `ComputerId`;
guest paths and bytes never enter block-entity NBT or a JVM-side mirror. Every computer owns a private persistent root tree, including writable `/boot`, `/bin` and `/home`. The world store lives under `<world>/compukters/filesystems`, performs bounded
I/O on its own worker, flushes active generations on world saves, and drains, flushes, and closes before server shutdown
completes. A permanent `lock` anchor carries a process-lifetime exclusive OS file lock: a live second server is
rejected, while orderly close or process termination releases ownership without deleting the anchor. Removing a
computer through the player destruction lifecycle closes its machine before creating a
recoverable tombstone; ordinary block-entity removal during chunk unload captures execution before closing the current machine and preserves
its filesystem.

## Execution hibernation

Unloading a running carrier and orderly server shutdown publish a bounded native logical checkpoint under
`computers/<ComputerId>/execution` in the world filesystem store. Publication first flushes its exact filesystem
generation, then writes a temporary file, syncs it, renames it atomically and syncs the containing directory. The
versioned envelope binds ComputerId, runtime identity, execution schema and filesystem generation, with a whole-file
integrity digest. It is separate from Guest executable artifacts and contains no native pointers or Minecraft objects.
See [native ABI](abi.md) and the VM's `docs/architecture/computer-checkpoints.md` for the exact formats and bounds.

Restoration runs on a VM actor worker and executes no Guest instructions during admission. It re-verifies pinned
root and child executables and reconstructs execution, terminal, filesystem handles and process scopes. Server-thread
addon hosts then rebind portable resource descriptors. Only after rebinding succeeds does the actor durably discard
the stored checkpoint and resume execution. Timers retain remaining ticks; unload time and admission time do not count
as sleep. Every carrier gets fresh machine/compiler epochs and per-tick instruction credit. A restoring carrier retries admission
once per tick while waiting for its predecessor to release the filesystem lease.

Native bootstrap uses the existing restoration handshake off-thread. Owner-side addon rebinding precedes native
fleet adoption; unload before restoration consumption preserves the original durable checkpoint without requiring
owner result pumping to close the temporary session.

Accepted world completions drain before capture. The native carrier retains confirmations of physical redstone
writes even after their Guest scope stops, and drains them before capture without advancing Guest. Undelivered redstone, sound and addon operations receive catchable
unavailable failures; restoration never repeats their physical effects. Pending compilation retains its original
source bytes and may be resubmitted without applying a stale worker response.

A missing required checkpoint, corruption, incompatible runtime/artifacts/capabilities, filesystem generation mismatch,
or failed addon resource rebinding abandons saved execution, logs the failure and cold boots from the installed `/boot/init` while retaining
ComputerId and the complete filesystem. Partial restored resources are released before fresh execution starts. Explicit
`/compukters reboot x y z` requests the same fresh boot without attempting restoration. Clean halt/shutdown stays
powered off across block-entity reload.
Addon hosts must implement checkpoint capture and restoration, including mutable tokens and resource leases;
unsupported or failed capture logs the failure, discards any stale execution checkpoint and closes native execution
normally so the filesystem can flush. The next load cold boots; unsaved execution and addon state are lost.
Sable's observation host is stateless and opts in. Propulsion captures ordinary/vector engine command state and
program ownership descriptors, using persistent engine UUIDs through the shared peripheral session. Resource
rebinding restores power, steering and thrust overrides before Guest execution continues; missing/replaced engines
remain stale, and ownership conflicts abort restoration and release partially acquired leases. Engine startup,
nozzle interpolation and construction physics remain upstream-owned. Thrust may lapse while the computer is unloaded
or restoring; physics is not paused. Unused Create, Connected and Aeronautics hosts opt in with empty state;
active unsupported Create resources, Connected battery sessions and Aeronautics servo sessions still reject
capture and select cold boot.

## Close barriers and persistence work

The Minecraft filesystem registry accepts owner-thread close attempts. A null result explicitly means admission
pressure before fencing, while a returned future is an accepted terminal barrier, including an immediately failed one.
The registry retains one callback per pending identity and rotates deferred attempts, at most sixteen per pass on the
server pre-tick; no unloaded block tick or worker-side resource capture is needed. The pre-tick retry callback uses
a canonical world key resolved during server startup, with no filesystem path resolution during ordinary retries. It does not retain addon snapshots
between refused attempts. Accepted operations are never retried. During server shutdown the registry repeats the
same bounded retry pass without pumping ordinary actor results. The runtime and peripheral leases remain owned
while admission is pending.

The Minecraft filesystem registry consumes asynchronous machine-close barriers. An unloading computer retains its
attachment until the barrier completes and the final generation is flushed; destruction defers its tombstone until
that point. Ordinary release does not wait for VM completion. Only the server-stopping hook waits for the combined barrier
after starting all outstanding drains. A failed close barrier keeps the store unavailable to protect any native
machine that may still be running.

Player destruction first releases the owning carrier's lease. A deletion request can join a pending close or
reserve an idle identity. It cannot initiate a close for an active owner. If a duplicate block requests deletion
while the owner is active, recovery is pending, or a new identity cannot be reserved at capacity, the server
logs a refusal and leaves the files intact. No delayed deletion is queued for a future owner.

The shutdown wait times out after **10 seconds without progress** or **120 seconds total**, whichever comes first.
About every 100 ms the registry compares the counts of computers awaiting admission (`deferred`), closing their
VMs (`closing`), and finishing storage operations (`persisting`). A change in any count resets the inactivity timer.
Repeated refusals leave it running. About every two seconds the server logs these counts and the number of
computers that have finished (`completed`).

Native flush, tombstone, recovery, and store close run on one lazy persistence executor per world, outside the
registry monitor and outside both the server tick and VM actor workers. Each world captures the configured VM actor
capacity when its store opens and admits at most that many computer identities, including pending removal/recovery;
each identity owns at most one queued or running token.
Repeated saves coalesce to the latest requested generation. The identity remains unavailable until final persistence
completes, so a quickly reloaded block retries attachment instead of opening a second machine. Failed background
carrier admission is retried once every 20 block-entity ticks; explicit terminal access may retry immediately.
Persistence failures are logged once, fail outstanding lifecycle futures, and prevent unsafe reattachment or store
close. Initial store opening happens during server startup rather than an ordinary computer tick. Calls sharing a
native world-store handle are serialized by a fair lock across VM actors and persistence work, while ordinary VM
execution stays on actor workers.

Initial system installation can temporarily exhaust the bounded native persistence queue. Both JVM transports
preserve `StoreBusy` as a typed transient condition. The carrier retains one lifecycle stage and retries at most
once on a later server tick, including mailbox admission pressure; it does not poll on an actor worker or enlarge
the persistence queue. Its boot future remains pending until a definitive result. Busy checkpoint restoration and
consumption retain the saved execution and already rebound resources. Shutdown, replacement and close cancel the
pending stage; accepted actor work still drains through the existing close barrier. Other storage and admission
failures keep their existing failure and restoration-fallback behavior.

## Native store boundary

The native C ABI exposes opaque world-store lifecycle operations, machine creation inside a store, stateless
artifact verification, dedicated bounded compilation request and completion calls, and typed scalar or structured-record host-request completion, plus categorized human-readable failures.
The [native ABI reference](abi.md) owns the scalar/record wire encoding and bounds. Kotlin can select a world
store, identify a computer, request flush, tombstone, or recovery, and route compiler results, but it cannot perform
arbitrary guest file operations. Guest code reaches Rust-owned state only through declared capabilities. The guest
machine-creation calls carry a bounded, versioned schema for optional host capabilities; Rust validates and owns that
schema before admitting the executable, so addon operations use the same typed verifier contract as built-in devices.
The instruction-limited advance (introduced in C ABI 16) returns retired instruction count separately from the existing
weighted guest and maintenance budgets. The earlier advance wire result and its meaning remain unchanged.

## Tick permits

Server tick requests enter actor mailboxes with a deferred permit. After block entities and benchmark carriers submit
their requests, the NeoForge post-tick hook divides aggregate instruction capacity among the submitted runnable
computers and releases their permits. World effects remain ahead of each permit, while later actor commands stay behind
it. A deferred permit releases its worker token while waiting for the post-tick allocation.
The Guest `Path` facade exposes typed metadata, bounded byte transfers, strict UTF-8 conveniences, directory
snapshots and guarded atomic replacement drafts. Rust validates paths, permissions and quotas throughout the writable root tree. Immutable read snapshots and unpublished drafts belong to each process and are retained
in logical checkpoint schema 3 (native ABI 23); completion aborts unpublished work. The shell and editor map stable failures to user-facing
diagnostics. Executable installation remains a Rust-owned filesystem transaction and never accepts a host path.

## IDE target operations

The IDE target protocol is a separate bounded host interface rather than direct filesystem ownership. After attaching
to a target, the client may inspect supported filesystem metadata and content, upload an artifact for verification,
observe the destination revision, and deploy using a verification ticket plus the expected revision. Heartbeats and
detach bound the target attachment lifetime; revision conflicts require an explicit retry or user confirmation.

Server-side IDE verification, deployment, canonical input, and filesystem operations may suspend until the runtime
answers. The request transport admits at most 256 pending operations per server and four per player, including
suspended work. Verification retains its upload staging reservation while awaiting the runtime, and a candidate
returned after its target lease ends is closed instead of becoming a ticket. The IDE terminal also supports suspended
open, resync, input, and polling operations. Each viewer has at most one pending poll; replies are checked against the
current viewer session and machine before publication. The standalone terminal uses the same bounded asynchronous
transport as the IDE terminal, and its viewer state is discarded when the server stops.

## Display canvases

A dimension's `DisplayStorage` is the sole authority for published display pixels, density, geometry, membership and
name and whole-screen opacity. Directory format 2 stores packed RGB bytes with strict dimension, allocation, member and payload checks, plus an attachment flag, six-face geometry and an opacity byte. Format 1 remains readable as ordinary horizontal block displays with opacity 255. Attached tile UUIDs live in this directory; backing blocks receive no display block entity or copied image.
A directory allows at most 128 screens and 1024 logical block positions, including holes. The final panel's destruction
deletes its screen; unloading panels leaves the record intact. Panel NBT retains only instance UUIDs.

Computer resource snapshots store display leases and private, bounded frame drafts for suspended execution. They do
not store or replay published images. Saving the world during an open frame saves the previous published canvas;
the computer checkpoint independently retains the draft for successful resumption.

## System installation and content sharing

A bounded `CPKTSYS\0` version-1 image supplies initial `/boot/init` and `/bin` programs. It seeds ordinary
`/bin`, `/boot` and `/home` directories and cannot target `/home`. Initialization publishes once as a flat
journal transaction. Existing computer generations restore only their persisted tree; supplying a different
package does not replace edits, deletions or saved execution. Explicit `/compukters system-update x y z`
uses the existing Game Master command permission, closes active execution on its actor, discards its execution
checkpoint, atomically reinstalls package paths, waits for durability, and boots the installed entry point.
This operation can repair a deleted or invalid entry point without running Guest code. It preserves `/home`
and paths absent from the package. File/directory conflicts require explicit repair and leave all files unchanged.
It does not remove obsolete or user-added utilities automatically. Plain reboot changes no installed files.

Namespace journals/checkpoints use version 2 and persist all root descendants. Logical execution envelope/schema 9
contains that same complete tree and rejects old formats. All replacement payloads become durable before one
batch journal record can become visible; recovery admits either the old or complete new distribution.
Quotas charge logical bytes per computer regardless of physical sharing, including installed system files.

World file objects live under `objects/<first-two-hex>/<sha256>`. Computer trees store object references;
identical binaries copied or installed by compilation converge on the same object. Live immutable bytes are
also shared across native namespaces and snapshot readers. Editing replaces one namespace reference; readers
and running programs retain their pinned version. Live verified execution images have their own weak identity
registry. Neither registry is a durable cache. Filesystem collection uses persisted roots; running execution
and hibernation retain their own program bytes, so deleting a pathname cannot invalidate them.

The server compiler already coalesces identical outstanding build identities and caches successful validated
artifacts. Its cache is independent of installed file objects and may be removed without deleting programs.
Build identity includes logical source paths and compiler/platform inputs, so equal source text at different
paths is not promised to produce identical debug metadata. No binary is trusted merely because its digest
matches a cached live program: verification and per-computer admission remain mandatory.

Managed heaps in envelope/schema 9 retain their initialized backing prefix and logical quota.
Unallocated tail payload bytes are absent; all allocated blocks and allocator metadata must fit
inside the saved prefix. Restoring a small heap preserves its small allocation and permits later
growth without changing Guest reference offsets. Earlier execution envelopes use the existing
filesystem-preserving cold-boot fallback.

Frame arenas likewise retain their initialized prefix and full quota in schema 9. Lazy active
and suspended-task record buffers restore at their saved lengths, with depths and ownership
validated against the admitted program and scheduler. Runtime 0.28.0 / C ABI 28 identifies this
persisted-state change; previous execution envelopes cold boot while retaining the filesystem.
