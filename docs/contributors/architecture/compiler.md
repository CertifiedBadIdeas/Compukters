---
layout: default
title: Compiler, platform and library linking
section: contributors
permalink: /ARCHITECTURE/compiler/
---

# Compiler, platform and library linking

[← Architecture](../architecture.md)

* On this page
{:toc}

## Platform declarations and value representations

Built-in Guest Kotlin declarations are authored in `guest-platform` as separately versioned modules. Its build
produces only the canonical base platform bundle consumed by both compilation and IDE analysis. Optional integrations
own and build their Guest declarations as addon bundles against that base; `Compukters-Addons/create`, `Compukters-Addons/sable` and `Compukters-Addons/propulsion` own independent integration bundles.
The public `ru.lazyhat.compukters.addon` Gradle plugin resolves an isolated builder, base bundle, Minecraft-independent
host API, and thin target adapter from one independently versioned SDK release by Maven coordinate. The SDK version
changes with its public compatibility boundary rather than every Compukters release. The plugin derives the wire
schema and bindings from Guest Kotlin declarations, validates a checked-in selector lock, generates the typed JVM host
contract, and packages the resulting `.cagb` in the independent addon JAR.
`platform-bundle` owns the base bundle model, codecs (including the compiler-independent native metadata envelope),
module graph, and default imports; `platform-k2` exposes that metadata to K2 without making the K2 implementation
part of the platform format. Source/metadata consistency validation belongs to `PlatformMetadataCompiler`.
An IDE adapter can therefore compile its symbol provider against the IDE's own K2 build while reading the same
metadata envelope. Moving this codec does not change its format or any bundle identity.

## Default arguments and loops

Constant `Int` and qualified enum-entry defaults cross this bundle explicitly; compiler lowering materializes an
omitted platform argument without a JVM-style mask dispatcher. The bundle also represents explicit null defaults and array-receiver-size defaults. Project function defaults use admitted Guest expressions lowered at the call site. Receivers and explicit
arguments are evaluated and saved before temporarily binding callee and default-owner parameters. Missing
arguments then evaluate in parameter order, with bindings and generic substitutions restored after nested
calls. Inherited defaults use their declaring symbols while the final call retains virtual dispatch.
Default-only generic helper calls participate in specialization discovery. Recursively expanding the same
source default produces a bounded target diagnostic instead of unbounded compiler recursion. None of these
source expressions are encoded into the platform bundle or require a new VM instruction.

Default-only function-reference adaptations compile the checked K2 adapter body with the ordinary
function compiler. A bound leading adapter parameter maps to a closure capture and is excluded from
invocation arguments; its source expression evaluates when the closure is constructed. Adapter calls
therefore share scoped default evaluation and dispatch with direct calls, without mask dispatchers or a
new artifact representation. Unsupported signature conversions retain target diagnostics.

Before capture discovery, `GuestLocalSpecialization` materializes concrete generic local declarations
and generic top-level lexical owners, including their generic callers. Anonymous callbacks and
callable-reference adapters trigger the same owner materialization as named local declarations;
otherwise their signatures and captures could retain unsubstituted owner type parameters. It shares typed
IR deep-copying
with inline specialization: each owner copy remaps its lexical symbols and substitutes only that owner's
type parameters, leaving nested generic parameters for their own specialization. Recursive calls reuse
cached concrete variants; calls that change type arguments discover distinct variants. This gives closures
and mutable cells concrete per-owner layouts before managed types are assigned. The lexical pass shares
the 256 function-variant budget with ordinary emitter specialization and bounds expansion depth to 64.
`testKotlinGenericLocalFunctionsVmConformance` exercises these paths without a runtime or ABI change.

`prepareGuestFunctionBodies` returns the concrete function/class instances and executable lexical roots
before capture discovery. Function/class dependencies and copied local declarations iterate to a fixed
point. A generic member instance retains its source declaration for dispatch/signature identity and a
separate symbol-remapped concrete declaration for executable bodies. The shared IR copier substitutes
owner parameters while preserving nested local parameters until lexical specialization. Copies retain a
generic-equality origin so Float/Double specializations keep boxed NaN and signed-zero semantics; the
collection value conformance also exercises generic class comparisons and floating map keys. Member bodies
are cached per declaration and concrete class instance; recursive calls and member references retain
the source dispatch symbol while returns target their concrete executable copy. Generic class discovery defers unresolved lexical types rather than treating
them as concrete instances. `testKotlinGenericClassCapturesVmConformance` exercises owner retention,
all primitive signatures, shared cells, dispatch and small-heap collection without a VM/ABI change.

Direct generic ordinary methods extend function-instance identity with both concrete method arguments and
concrete owner arguments. One substitutor and the typed IR copier cover both parameter sets before lexical
normalization and dependency discovery; canonical member symbols still own call lookup. Concrete method
defaults share the same copied parameter and closure symbols as capture layout. Function discovery bounds
method variants with the existing function budget. Artifact ordering groups all variants with their owner's
other methods, preserving contiguous nominal method ranges; concrete method arguments distinguish their
names. Generic virtual/interface dispatch and generic callable references retain source diagnostics.
`testKotlinGenericMethodsVmConformance` executes this path through the unchanged artifact and VM contract.

Generic ordinary class initialization uses one typed symbol copier per concrete owner for the primary
constructor, class receiver, backing-field initializer expressions and `init` bodies. Original class,
field and constructor identities continue to own layout and lookup; copied lexical symbols own execution
and captures. Concrete initialization roots participate in dependency convergence, closure/cell discovery
and literal/import collection. Constructor emission walks the original declaration order while reading
its corresponding concrete expressions and blocks. Call-site defaults use the copied constructor
parameters, so their captures match the concrete caller argument bindings. Local declarations inside
initializers remain static local functions even when K2 gives them a class parent; they do not enter
member dispatch tables. `testKotlinGenericInitializerCapturesVmConformance` verifies these paths without
a runtime or ABI change.

Named local functions are discovered before closure layout. A fixed-point free-value analysis includes
captures required by local callees and referenced helpers. Direct calls prepend hidden typed capture
arguments; reassigned variables use the same capture cells as lambdas. Local declarations are static
artifact functions, including declarations whose K2 parent is a class initializer. References use the
existing managed closure adapters and retain captures across the enclosing return. No new instruction or
artifact ABI is introduced. `testKotlinLocalFunctionsVmConformance` covers recursion, default arguments,
all primitive capture families, nested helpers, constructor initialization and independent escaping cells.

Callable signature discovery also visits concrete constructor parameter and backing-field types before
class layout. Constructor signatures and fields use the same generated callable interfaces as locals and
ordinary function parameters. Field writes preserve the existing exact-signature policy, including default
accessors, custom backing-field writes and body initializers. Generic owners substitute their concrete types;
managed field references preserve closure/capture reachability without new runtime instructions. Callable
invocation lowers arguments using the expected parameter types, including typed null arguments.
`testKotlinFunctionFieldsVmConformance` exercises these paths.

Callable shape identity ignores outer reference nullability. Nullable-only local declarations participate
in signature discovery, including recursively nested callable parameter/result types; nullable backing
fields and parameters use the same generated interface. Exact signature checks admit typed null and
reference nullability changes while still rejecting variance between different signatures. Constructor
default evaluation scopes its concrete class type substitution before checking and compiling expressions.
Safe invocation reuses normal K2 null branches and existing reference instructions. Safe Unit results use
the canonical managed Unit singleton or null, while direct Unit calls retain their zero-slot result.
`testKotlinNullableCallbacksVmConformance` executes callback replacement/reset under a 64 KiB heap, keeping
an older alias live across 200 allocations of 12 KiB captured arrays with mutable capture cells. No artifact
encoding, instruction or GC protocol change is introduced.

`CovariantInterfaceBridges` selects compatible read views between concrete instances discovered in the
combined program and source-library IR. It checks declaration-site `out` bounds and substituted method
signatures without enumerating unused nullable, supertype or Cartesian argument combinations. Type arguments,
type-operator operands and actual linked-library signatures participate in discovery. Interface parent edges
express reference and nested result covariance. Concrete implementations receive result-adapting methods
for scalar, Unit and value-class results; managed value-class method tables share those methods. Results
widened to `Any` use reference forwarding because artifact interfaces cannot have a class parent.
Bridges reuse normal function lowering and managed boxing/casts, retaining the original object identity.
Parameters and callable result signatures must remain unchanged. The existing class/function budgets and
4096 generated-method bound remain enforced. Sequence and generic-library conformance exercise these paths.

Canonical `IntRange` and `IntProgression` declarations let K2 resolve ascending, descending, and stepped `Int` loops.
The compiler recognizes only their canonical `for` shape and evaluates start, end, and step once into scalar registers;
no range or iterator object enters the VM. It validates a positive step before iteration, calculates the next index in
`Long` to avoid `Int` overflow, and retains a loop-header quota safepoint. Stored progressions and non-Int range loops use ordinary Guest library classes and iterators; the allocation-free optimization is specific to the recognized direct `Int` shape.

Text iteration uses the ordinary managed `CharSequence.iterator` / `CharIterator` library path, including
String, StringBuilder and Guest implementations. It traverses UTF-16 units and allocates an iterator;
there is no direct text-loop allocation optimization. The generated canonical runtime owns CharSequence
and String's interface methods; final specialization emits one canonical CharIterator base class.

Direct primitive and reference-array `for` loops follow the same canonical-shape rule: the compiler snapshots the array reference, loads
its length, and reads each element with existing array instructions at the current index. The loop header retains its
quota safepoint; no iterator object is created. A source variable may be reassigned without changing the traversed
array, while writes to that array's elements remain visible to later iterations.
Reference-array loops share the indexed-read path for concrete generic element types and nullable/value-class
storage; non-null value-class elements unbox before the body. `Array.iterator` is a structural external
declaration consumed by canonical-loop recognition; stored iterator calls remain unsupported.
Loop jumps select an active loop by K2 IR identity, so labels also work across different loop forms. The target
records its enclosing `finally` depth and condition or advancement point. Only cleanup scopes crossed by the
jump execute; cleanup can replace it with another exit. Optimized `for` loops emit an advancement block only
when the body can fall through or has a continue targeting that loop.


Library compilation exports every enum cache together with its concrete collection read views. Its class
specialization budget is 1024, separate from the existing 256-class project budget; the generic function
budget remains 256. This keeps whole-platform exports bounded without reducing the immutable list contract
or increasing user-program expansion limits.

## Value representations

Scalar value classes retain their scalar representation for direct typed calls. Nullable/Any/interface boundaries and reference
collection storage use ordinary nominal managed wrapper classes with payload fields matching the value layout. Canonical platform and addon
libraries export the wrapper type and payload field through existing type/field links; consumers import these instead
of introducing a second nominal identity. Source value classes own their application-local wrappers. Equality checks
nominal type and payload, hashing uses the payload, and virtual toString dispatch preserves default or custom rendering.
Wrappers carry the value class's interface parents. The established direct scalar fast path applies to single `Int`/`Boolean`/`Char` layouts; other payload layouts use nominal inline values. Concrete interface implementations get virtual bridges that
read the scalar receiver and call its static implementation; an underlying-property getter returns that payload
directly. Inherited interface defaults use existing interface dispatch, including concrete generic specializations.
Scalar boxing uses ordinary managed classes and the established ABI. Multi-field and other non-scalar
value layouts use ABI 1.15's nominal inline types and compact frame components for direct calls and locals.
Reference contexts box flattened payloads through ordinary managed fields; nested source properties retain
source grouping for hashing/text. Libraries export the direct inline type separately from its managed class
and export every payload field. Consumers import both identities, including concrete generic layouts; linker
signature matching resolves nominal inline identities across modules. Bound method references store the
boxed receiver in their closure environment and reconstruct its direct layout before static invocation.
Constructor references reuse constructor lowering, including argument layout and initializer execution.
References to stateless trusted platform object methods use the same receiver-free signature as direct calls,
so factories such as `Matrix4f::perspective` do not capture an absent runtime companion instance. Managed
object and companion methods retain their ordinary receiver capture.
Compiler and IDE sessions share `CompuktersLanguageVersionSettings` so native multi-field declarations
receive consistent frontend analysis.

Nullable `String` and supported Guest class source references use the artifact's existing nullable reference types and
`Null` instruction. K2's safe-call and Elvis branches lower through ordinary verified control flow, with reference
casts when a non-null branch joins a nullable result. All twelve nullable primitives use their distinct nominal managed boxes or null. Safe casts and non-null assertions on value classes preserve their direct layout; see the [language contract](../../developers/kotlin/nullability.md) for the tested boundary.

## Generic-array storage specialization

Array discovery runs after concrete generic function/class substitution. Each admitted `Array<T>` has a
nominal application array type; non-null primitive elements select the same `GuestPrimitive` scalar and
storage width as dedicated primitive arrays. This preserves `Array<Int>` versus `IntArray` type identity
while reusing allocation, indexed access, loops and bulk-copy instructions. Nullable and heterogeneous
arrays retain nominal reference element storage. Array-to-`Any` transitions preserve the array reference;
scalar-to-reference transitions use the existing primitive boxes.

Copies retaining compatible storage use `ArrayCopy`. Resized generic copies return `Array<T?>`, so dense
primitive sources use a charged scalar-load/box/store loop. The same conversion handles `copyInto` to
nullable and `Any` destinations. Entire source/destination ranges are checked before writes with
subtractions only after non-negative endpoint checks, avoiding overflow and preserving empty-range errors.
Scalar/reference layouts cannot alias; compatible layouts keep VM overlap handling. Loop headers and
allocations use ordinary safepoints and GC roots. Existing artifact encoding and runtime ABI are unchanged.

## Reference-array initialization

The canonical `Array<T>(size, init)` constructor is lowered with the same existing allocation and charged
index loop as primitive-array initializers. Size and callback expressions evaluate before allocation;
`NewArray` enforces negative-size errors before the first callback invocation. Function-interface calls
produce each value in ascending index order, and value-class results are boxed at the reference-array storage
boundary. Concrete generic container specializations retain their callback and element shapes; bare type-parameter array
construction retains K2's reification requirement, and reified inline functions remain outside the Guest subset. Allocation,
exceptions, suspension and GC use the ordinary VM mechanisms; Kotlin does not run the initializer on the host.

## Compilation, specialization and linking

The trusted server JVM owns compiler scheduling, diagnostics, artifact production, and the server-global
content-addressed cache. The Rust machine validates guest paths, captures an immutable source snapshot plus filesystem
preconditions, and suspends only the requesting foreground process. The server tick submits and polls bounded compiler
work without waiting on the worker or cache. On completion Rust re-verifies the complete artifact and atomically
installs it only if the source and output preconditions still match. Native buffers remain caller-owned and no Rust
pointer enters Kotlin.

## Compiler preparation and caching

Compiler service initialization runs in `ServerStartingEvent`, after the world filesystem store is opened.
Ordinary computer creation and target-profile requests require an already prepared service and cannot lazily unpack
worker resources on the server tick. Worker compilation remains asynchronous; this changes the preparation phase,
not the compilation scheduler or wire formats.

Compiler worker launch defaults live in `compiler-client`'s compiler-specific `WorkerLaunch`:
512 MiB maximum heap and 256 MiB metaspace. Both NeoForge server and IDE callers use these defaults;
the separate analysis worker keeps its own bounds. The 30-second compilation deadline is unchanged.
A ship project using six addon APIs retained roughly 290 MiB after collection and compiled in
2–4 seconds at 512 MiB; the same project exhausted a 256 MiB heap. This is a host compiler
resource bound, with no Guest memory, language, artifact or runtime ABI change.

Each pinned compiler adapter retains prepared library artifacts, symbol links and resolved source-library FIR for
its most recent validated module selection, keyed by module names and content hashes. A different selection disposes
that one entry; failed preparation is not retained. Module closure and addon payload identities are still checked on
every request before reuse. Only admitted platform and addon modules enter this cache; project files and prospective
user source libraries require their own source invalidation policy.

The retained entry owns a library-only compiler environment. Each request creates a fresh project/PSI environment and
source session over the same admitted metadata symbols, preserving built-in type identity across module boundaries.
FIR-to-IR uses K2's reusable-FIR configuration when source libraries participate: ordinary KLIB conversion clears
resolved declaration bodies and cannot safely consume the same FIR twice. IR, lowering/specialization state, source
snapshots and request limits remain specific to each compilation. Canonical intrinsic registries index admitted
handlers by full callable name and signature once; lookup still filters by source-module ownership or selected
modules and rejects ambiguous matches. Each compilation session snapshots platform function links and indexes
all overloads by symbol. These indexes contain immutable declaration metadata, not project IR or resolved calls. The worker closes the retained environment on
shutdown. `K2CompilerAdapterTest` compares fresh and reused artifacts while alternating project declarations and
generic specializations, including an unresolved reference to a previous project's function and subsequent recovery.

The prepared selection also owns `PreparedLibraryModules`: semantic hashes and export indexes keyed by module
instance identity for its immutable library artifacts. Specialization lookup preserves duplicate exports and
canonical defining-library precedence. Each link supplements this metadata with request-local caches for project,
pruned and relocated modules; those caches never grow the retained library entry. Mutable project files and future
user libraries cannot reuse library metadata without an explicit invalidation policy. Replacing or closing the
prepared selection releases its frontend and linker metadata together.
Hash-only encoding checks debug sizes and source coordinates without materializing debug sections. Full artifact
encoding still includes those sections. The compiler adapter uses `LibraryModuleLinker.linkAndWrite` to assemble,
validate and serialize the executable once. The write applies the stricter of the ordinary linker ceiling and the
request ceiling for every resource, retaining the request's diagnostic budget. Ordinary `link` callers still receive
a validated model and an exception for invalid linked artifacts; the serialized API returns writer diagnostics.

The packaged tooling payload is validated and published beneath `<world>/compukters/compiler-worker`; temporary
worker state is kept separately beneath `<world>/compukters/compiler-temp`. Successful server artifacts are stored
beneath `<world>/compukters/compiler-cache/v1`, shared by every computer and dimension in that server world, and reused
after restart. Cache keys cover the ordered source snapshot, compiler and payload identity, target, selected trusted
platform modules, and compilation limits. Cache publication and cache hits both pass the stateless Rust artifact
verifier over FFM; runtime admission quotas are deliberately not part of cache validity.

## Specialization and library ownership

`KotlinProjectLowering` coordinates body preparation, layouts, emission and artifact assembly.
`GuestPlatformLinking` owns library symbol discovery and deterministic import binding. Discovery returns
source-symbol links before layout; binding runs after value-class component discovery and allocates type,
boxed/inline value, field and function imports in their existing canonical order. Its bound tables serve
both artifact assembly and function emission, including imported payload fields. `FunctionCompiler`
receives the library dependencies as `GuestFunctionImports`; register, block, capture and default-expansion
state remains local to each function compiler. This phase split preserves the artifact format and source
versus concrete function identity used by specialization and dispatch.

Guest generic functions and supported generic classes are specialized before artifact writing. Final classes,
concrete value classes and the admitted abstract/open generic provider hierarchies share the bounded specialization model.
Ordinary generic subclasses retain substituted superclass layouts. Final generic method discovery
resolves K2 fake overrides to the executable declaring method; discovery, field-accessor lookup and
call emission share traversal of the substituted superclass graph. Specialization identity belongs
to the original declaration and its instantiated owner, independent of the subclass used at the call site.
Function and class specializations are discovered together until no further dependencies appear, including helpers called from generic
members whose bodies introduce other generic classes. The VM receives ordinary
concrete function and class records, with typed scalar or reference fields and calls. Platform ABI 3 records the
symbol and signature of each declaration requiring source compilation: generic implementations, classes with generic
supertypes, members of those classes, inline bodies, and their specialization-dependent callers. One module can retain an ordinary precompiled library fragment
alongside those source bodies. The compiler resolves each source library as a separate Kotlin module over one shared
metadata session, preserving `internal` and `private` boundaries. It includes canonical sources for resolution and
specialization but binds ordinary implementations, including private helpers, to their compiled fragment instead of
emitting them again in the consumer. Kotlin source visibility still governs access to those helpers. Ordinary function
exports use the qualified declaration symbol and canonical signature, so same-name functions in different packages or
owners remain distinct even when their lowered signatures coincide. Fragment assembly retains exported
implementations, complete exported class/interface method ranges and their dependencies. Final application linking
retains methods reached by calls, imports and class initializers, then closes over matching name/parameter-count
candidates on reachable types for every retained virtual or interface-owned declaration. This conservative closure
preserves implementations, inherited methods, interface defaults and bridges required by native admission, even for
virtual declarations reached through direct calls. Newly reached types and method bodies extend the closure until
stable. Relocation rebuilds both method start and count while preserving contiguous order. Fields remain conservative;
unused methods and their otherwise unreachable dependencies disappear without changing the executable format or ABI.
Minimum semantic Runtime ABI is recomputed from the remaining instructions and types, including ABI 1.10 when an
array or exception root retains superclass methods; deleted method bodies cannot implicitly supply that requirement.

Tooling normalizes dependency module indexes into symbolic identities before linking so a shared library retains one owner across
fragment containers. The final executable restores concrete indexes. Generic binary templates are not part of the
platform bundle or VM artifact contract. Bundle format 10 and standalone module format 6 reject packages built before final specialization.
Selected addon modules can provide source templates through the same verified source-library path. Their metadata
carrier retains template declaration identities while the separate source carrier supplies the matching files;
sources are reattached before template validation. Standalone module decoding still rejects detached templates.
Managed object/companion instances use existing class initializers and static fields, including exported singleton
fields for independent libraries. Typed callback interfaces use names derived from their complete signatures and
participate in trusted specialization ownership, so producer/consumer discovery order cannot change their identity.
These changes reuse the existing bundle and artifact representations and do not change the native ABI.

The native addon contract backend analyzes annotated interfaces with the shared FIR augmentation, then
expands their original sources with concrete companions, command factories and separate internal handle
implementations. Only the expanded sources are compiled and packaged; analysis-only generated FIR bodies
are never used as executable implementations. Ordinary source bodies remain intact. Logical binding names
remain in `addon.lock`; distinct physical intrinsic owners in the library map to the same selectors. This
also permits a service's legacy logical binding owner to equal its public interface name.
`NativeGuestContractBuildTest` compiles actual standalone libraries containing interface defaults, MFVC
helpers, resource handles and command factories, checks preserved selectors/tombstones and exact packaged
sources, and covers a pure executable library without capabilities. The public Gradle addon plugin uses this
native pipeline. Trusted generic source templates link their private helper types and internal constructors
through canonical library symbols, including implicit no-argument constructors; Kotlin source visibility remains enforced. `K2CompilerAdapterTest`
(`source library generic functions and classes specialize in consumer`) covers helper reuse and rejected direct
constructor access. `ExternalAddonBuildTest` verifies a separate Guest project dependency, typed host compilation
and configuration-cache replay. `DeclarativeNativeIntegrationTest` compiles a consumer and executes interface
defaults, MFVC methods and partial batch failures in the real VM. The pinned IDEA adapter imports the same
module and dependency model; its actual Gradle import/reload tests are documented in the IDE support topic.

Default-argument metadata includes an explicit array-receiver size expression, evaluated from the already computed
receiver rather than re-evaluating its source expression, and an explicit null value distinct from an absent default.
Private Kotlin metadata format 6 carries the same defaults, including primary-constructor defaults without a receiver slot.
Ordinary public library constructors are linked as static functions receiving the already allocated object;
direct construction and superclass calls share argument/default evaluation. Their Kotlin bodies are compiled in
the owning library, not regenerated or bypassed by the consumer.
The standard library has one owner, `stdlib:core`: core helpers, inline scope functions, `repeat`, ranges, collections and portable `kotlin.math`.
Its generic and inline source bodies coexist with ordinary precompiled implementations.

Before library fragments are emitted, `PlatformSpecializationPlan` walks typed IR dependencies in reverse
from specialization-dependent declarations. Their top-level function/property or whole class/object owner,
and callers depending on it, remain admitted source declarations. Independent ordinary implementations and
value-class layouts stay precompiled. This partition uses canonical source provenance and metadata ranges;
KDoc does not change ownership. Fixed nongeneric collection read protocols retain canonical library owners.
The precompiler rejects remaining concrete generic specialization owners.

At final compilation, `GuestSourceLibraryDemand` follows dependencies from all project declarations through
the admitted library source owners. The shared graph includes signatures, body references, type operators,
defaults, initializers, generated collection factories/read helpers and enum-entry implementation dependencies.
Reached classes retain their complete initialization and dispatch surface; this is not method-level dead-code
elimination. Only reached source owners enter executable lowering. Other library symbols and value-class layouts remain available to
K2 resolution, constructor/component lowering and bridge lookup, while ordinary bodies bind to their precompiled fragments. Consequently, a
concrete generic owner receives one layout after program and library demand are known. Strict nominal-owner,
layout and member validation remains in place. Source visibility is unchanged; no VM generics or binary IR
templates are introduced. FIR validates packaged source modules; target lowering of deferred bodies occurs
in the final consumer. Library changes require rebuilding packages against the new format contract.

Collection value semantics add internal read-only nominal protocols after frontend analysis. Generated bridges
use the concrete receiver's typed size, iterator and entry reads, boxing only returned values; trusted hash
containers use internal Any-key lookups, while custom reference implementations scan typed elements/entries.
Protocol methods have reserved artifact names separate from user declarations. Covariant source views
exclude these compiler-only protocols as widening targets. The protocols participate in
trusted specialization ownership, so a precompiled library and consumer agree on their type and method identity.
Repeated lowering of reused library IR retains the existing synthetic wrappers as executable roots; source
declaration collectors omit their undefined offsets. They expose no source API or mutable widening and
reuse existing dispatch, boxes and artifact representations.
User-defined concrete type arguments retain their qualified identity, with a separate root-package namespace, rather than
Kotlin metadata's short display names. User classes named `String` therefore cannot reuse a built-in String variant.

Inline source normalization admits top-level functions and methods of named objects and companions.
Generic object methods specialize under their original owner, preserving the dispatch receiver; class
traversal snapshots tolerate new variants. Unused inline templates are removed recursively from objects,
while runtime-referenced methods remain available. Ordinary class/local, suspend and reified inline
methods remain outside this subset. The expansion and specialization budgets are unchanged.

## Built-in module graph

Math public functions and extension getters are ordinary canonical library bodies; their internal
floating primitives resolve through exact trusted signatures and emit ABI 1.16 math instructions.
This keeps callable references on the existing precompiled library path. Integer helpers, arbitrary-base
logarithms and integer rounding compose ordinary Guest instructions. The owning numerical contract and
evidence are in [portable mathematics](../../developers/stdlib/math.md).

The complete built-in graph is `kotlin:builtins` → `stdlib:core` → `compukter:core`. Compukter core owns environment
and VM-runtime APIs: compiler, child processes, redstone, sound, text displays, terminal, filesystem, and cooperative
tasks. This includes the environment-dependent `kotlin.io` facade without changing its package or default
imports. Module ownership changes the canonical platform content identity, not capability operation schemas or the
VM executable ABI. Tooling and addons using removed split-module IDs must rebuild against the consolidated owners.

## Collection storage and universal views

The standard library publishes read-only lists and public `ArrayList<T>` with source bodies for specialization.
When consecutive platform libraries reuse dependency IR, collection value bridges retain their original
internal read-protocol declarations and methods. Lowering recovers those declarations from the existing
bridges and traverses their result types before using plugin-context lookup. This keeps protocol types
and interface dispatch available even when the next module cannot reference the internal class by name.
Bridge probing skips local types carrying enclosing arguments that do not instantiate their own declaration.
`listOf` and `emptyList` create fresh `ArrayList<T>` instances exposed as `List<T>`, with capacity equal to the
number of elements. Factories fill them through the specialized `add` method in source order. A read-only view can be
cast to `MutableList<T>` or `ArrayList<T>` and changed; it is not an immutable object. All twelve non-null primitive families use their corresponding primitive arrays, including compact Byte/Short and unsigned storage; reference and nullable storage uses typed reference arrays. Collection interfaces
and iterator methods are specialized in the consuming artifact. Covariant widening to `List<Any>` retains the same
list and backing array. The compiler publishes `get`, `iterator`, and `next` bridges with reference result signatures
alongside the typed methods. An `Int` read through `Any` allocates an ordinary managed `kotlin.Int` box; a reference
read preserves the element reference. The box's runtime type and i32 payload support checked `is Int` and `as Int`,
while typed paths remain unboxed. Direct `List<Any>` factories use a local nominal `Array<Any>` whose reference slots
hold boxed `Int` and supported objects; each value is converted once before storage. Direct source `Array<Any>`
factories and indexed writes use the same boxing boundary; array reads return the stored reference. `Collection<T>`
owns `size`, `isEmpty`, and `contains`; specialized lists publish an `Any` argument bridge for covariant `contains`
calls. `Iterable<T>` search extensions `contains`, `indexOf`, and `lastIndexOf` scan with the iterator, while the
`List<T>` index methods use direct indexed access and publish `Any` and `Any?` argument bridges for covariant calls. The
`Iterable<T>` predicate extensions `any`, `all`, and `none` specialize both the element and function value signature
before lowering calls to the predicate.

Lazy sequence filtering uses a one-value storage interface. Its internal factory selects
scalar fields for primitives and nullable fields for references. The filtering iterator tracks
occupancy and clears consumed references.

`MutableList<T>` is invariant. Each `ArrayList<T>` owns a replaceable typed array field.
Growth, shifting, searches, slot clearing and mutable iteration follow the Guest library
implementation. All allocations use metered array instructions. Read-only aliases share
the same list. Iterator bridges expose both read-only and mutable result signatures, and a modification counter
rejects stale iterator `next`/`remove` calls after structural mutations.
`ArrayList` is the sole library list implementation. Its indexed-search read-view helpers live alongside it in
`ArrayList.kt` and operate over `List<T>` to preserve specialization for typed, nullable and universal reads;
read-only and mutable views share the same iterator implementation with mutation checks and removal state. The compiler
uses one trusted collection read-view registry for bridge method names and additional interface types.
Library lists also publish nullable element read bridges for read-only views such as `List<Int?>` over `List<Int>`.
These views share storage: scalar reads allocate boxes, and reference reads retain identity. `filterNotNull` narrows
elements into a new typed list, unboxing nullable Int values and retaining non-null references. Generic smart-cast
arguments use checked reference conversions against their instantiated non-null parameter types.
Generic call arguments are converted against the specialized parameter types, so searching a widened `List<Any>`
boxes an `Int` argument before comparison. Universal equality over references uses the canonical virtual
`Any.equals(Any?)` method. Nullable `==` evaluates both operands once, compares null left receivers by identity,
and dispatches non-null left receivers. A literal-null comparison remains a reference test; explicit `.equals(null)`
still invokes the receiver. Root Any and arrays use identity, String compares UTF-16 content, and typed boxes compare
values with canonical NaN and distinct signed zero for Float. Primitive Float `==` retains IEEE semantics.
Generated data-class equals is an ordinary class method: it checks identity/type and compares primary-constructor
properties through the same scalar/reference contract, including nullable and object fields. Array properties compare
identity, while their generated hash uses content. Body properties do not participate. Custom/inherited methods and
compiled libraries share dispatch; there is no compiler-side enumeration of class layouts at each equality call.
Each nullable primitive uses a nullable reference to its nominal managed box. Conversion to the direct scalar checks the box and reads its
payload; nullable and Any boundaries preserve existing box references. Virtual hashCode and reference-default string
conversion are described in the [ABI reference](abi.md#runtime-abi-111) (Runtime ABI 1.11 and 1.10). This equality implementation reuses ABI 1.11
instructions without adding an opcode, C ABI change or persisted-state format. Compiled libraries must rebuild
against the updated canonical runtime module.

Nullable reference arrays have distinct nominal types with nullable element descriptors. `Array<Int?>` and
`List<Int?>` store the same managed Int boxes or null, while `List<Int>` retains scalar storage. Nullable and non-null
lists expose `Any?` bridges for reads, iteration, and searches.

## Typed collection access

The trusted `ArrayList<T>` declares a private nullable-element array so it can clear unused
slots. For a non-null primitive element, the compiler specializes that field to the corresponding
primitive array. Occupied slots must hold values of T. The compiler lowers construction, growth,
reads, moves and stores to typed array instructions and writes the scalar zero when clearing a slot.
Growth checks the new capacity in the Guest library and publishes the new array after copying.
Reference and nullable lists normally use regular array access, preserving reference identity.
Indexed public operations check the logical size and reject negative indices.

`GuestScalarLists` runs before layout. A local immutable binding must directly construct a nullable
primitive list. Every reference to the binding must be a recognized receiver in the same function.
Only size, clear, add, indexed assignment and immediate scalar Elvis consumers of get, set or
removeAt qualify. The last two retain the old element result. If each stored value is already a
non-null scalar, the pass specializes the list to that primitive and removes the unreachable default.
The original calls still evaluate the index and value in order and perform their ordinary checks.

For `Int?` only, explicit nulls and conditional expressions with eligible leaves may instead use
`ArrayList<Long>`. Sign extension leaves `Long.MIN_VALUE` available for null. The existing Elvis
temporary holds the widened value, with narrowing only on the present branch. Empty capacity
remains inaccessible through the logical size check. A slot uses eight bytes, so this trade-off
can increase memory for sparse lists. Null-only writes, opaque nullable inputs, captures, escaping aliases
and observable reference uses retain ordinary storage. These are standard typed arrays and scalar
registers in the artifact and checkpoint. The VM needs no list-specific execution state.

`GuestListLoops` identifies fresh, private lists and ascending indexed while loops.
The induction variable must have a non-negative constant initializer and a single unit increment
at the end of the body. The compiler loads the logical size and backing array once when it can
exclude structural changes, escapes and capture. It replaces reads at the tested index and stores
whose return value is unused. This applies to primitive arrays and to nullable elements with the
same representation as their array slots. Ordinary array conversions still box nullable scalars
and retain nulls and reference identity. Non-null references keep the getter cast. Calls that
consume the previous value still execute the list setter.
If these proofs fail, the normal checked list operations remain. A stable logical limit can also
guard grouped native reductions. The VM independently checks the physical array range and charges
the original bytecode, including scalar tails and interruption points.

An overridden default getter declared by a final class can read its own backing field directly. The
virtual getter remains available for calls through an interface. An implicit cast that immediately
follows the same checked conversion can reuse the checked register with the same nullability.

`HashMap<K, V>` owns an array of nullable node references. A lookup reads the table after hashing,
then traverses the collision chain using non-null nodes. Growth relinks the same entries. A lookup or update followed
by Elvis uses the same return analysis as an ordinary Guest function. The compiler does not need
the map's node layout or a second lookup to obtain the previous value.

The inline indexed assignment extension uses the standard hash map update routine when the receiver
is a `HashMap`. The update can skip converting the old scalar to a nullable result. Explicit `put`
requests that result. Both paths use the same hashing, equality, node replacement and insertion code.
Other mutable map implementations receive their usual `put` call.

`GuestNullBranch` recognizes the Kotlin IR null test and single-use result temporary. A safe call with
a non-null primitive success result followed by Elvis can branch directly to the fallback. The receiver
and key are evaluated once, and the fallback remains on the null branch. Normal lowering accounts for
the resulting instructions and remaining heap allocations. No changes to VM instructions or checkpoint
encoding are required.

### Nullable scalar returns

After generic specialization, `GuestScalarReturns` examines a call used directly as the left operand
of `?:` with a non-null primitive result. The target must be known. For an immutable receiver created by
a compiler-owned factory, `GuestConcreteReceivers` verifies the final override and the substituted
signature. Ordinary virtual calls with an unknown implementation keep their dispatch.

Every return path must yield a scalar of the requested type, literal null or another proven call.
The analysis follows blocks and exhaustive branches, including the null test in a safe call.
It charges the shared expansion budget before lowering, with a limit of four call levels and
256 nodes including argument and result overhead per site. Existing nullable references, unresolved
calls, nested declarations, suspension and exception handlers inside the producer retain ordinary calls.

The caller evaluates arguments once and binds them to the concrete body in a separate local scope.
A present result writes a scalar register. Null exits share the original fallback in the caller's
scope, so a return from that fallback still runs the caller's finally blocks. Other uses retain
the original function and nullable ABI. The emitted code can be larger at the call site.

## Small-function optimization

After mandatory inline normalization, `GuestIrOptimizations` runs project-only passes in a fixed order.
Scalar and reference helper inlining, receiver choice expansion, local alias folding and scalar replacement share one deterministic growth budget. The compiler
derives instruction costs, debug locations and live roots from the resulting program before serialization.
A new compilation may use fewer guest units. Interpreter and JIT accounting still use the same artifact.

Optional small-function inlining reuses Kotlin's common IR inliner and
selects project-defined top-level functions and methods of
non-generic value classes with a single leaf return expression, at most four parameters including receivers,
and non-null scalar/value-class inputs and results. Bodies admit constants, parameter reads, canonical external
primitive operations, default value-class getters and value-class construction. Ordinary reference-class and
object methods, generic functions, defaults, branches, mutation and nested source calls remain ordinary calls.
Trusted platform source stays outside this optional pass, preserving canonical native handlers.

A body is limited to 48 expression nodes. Declaration order deterministically selects candidates within a
65,536-unit projected growth budget, charging every call site for its copied body and argument/result scaffolding.
Over-budget candidates retain calls. The common inliner preserves evaluation of unused and repeated arguments;
ordinary definitions and callable references retain their identities. Existing lowering, linking and allocation
rebuild instructions, costs, root maps and frame requirements from the optimized IR. Source coordinates survive
copying; automatic inlining can change code size, instruction charges and physical call stacks. No new artifact
format, public compiler option or VM execution path is introduced.

## Branch conditions

In a condition, the lowering of a lazy Boolean expression connects each operand to the next operand
or the appropriate successor. It binds the destinations after lowering the operands so that a nested
exception handler covers only its own code. Negated compound tests can exchange successors. A simple
loop guard keeps the body on its true edge, preserving the traversal order for bounded JIT expansion.
An unconditional loop still has a header for back edges and continues. Boolean values used outside
conditions retain their ordinary result registers.

## Proven reference receivers

After mandatory inline normalization, `GuestStableLocals` scans project IR for assignments by symbol.
An initialized local `var` declared in a function becomes immutable in IR only if no assignment targets
it anywhere, including in loops, branches and nested functions. The pass excludes synthetic declarations
and `lateinit` locals. Writes to fields or collection entries leave the binding stable.

After small scalar helpers expand, `GuestLocalVersions` applies local static single assignment (SSA)
to eligible non-null reference variables. When every assignment is a separate statement in the
declaring block, each write becomes a fresh immutable local at its original position. Reads in its
initializer still use the previous definition. This lets separate allocations qualify independently
for scalar replacement. The pass charges the shared budget for each new local. Captures and uses
outside the declaring statement list prevent splitting.

For other eligible bindings the compiler keeps the mutable slot and records reaching definitions
per read. A direct assignment replaces the incoming definitions. A compound statement conservatively
joins its input with all writes inside it, covering skipped branches, loop back edges and exceptional
exits. If every arm of an exhaustive selection assigns the same local, the incoming definition
cannot reach the next statement. Above 16 inputs the analysis waits for a definite write to
start a new proof. A join can prove a common
type or factory but cannot identify which instance was selected. Inlined argument copies are analyzed
again before scalar lowering. No join metadata is emitted in the artifact.

`GuestConcreteReceivers` preserves concrete class information through stable local aliases. It refines
the local declaration and its reads together before specialization and capture layout. Constructors and
non-null final reference types provide proofs. Aliases retain them only
when their declared generic view has the same inherited type arguments. A covariant view requiring boxing or
other result adaptation keeps its original type. A selection with a final unconditional arm retains
a concrete type only if every arm proves the same type with the same generic arguments. The condition
and the selected object stay in place. Mixed or unresolved inputs retain ordinary dispatch.
Alias traversal is bounded to 64 levels.

An interface or virtual call may then select a unique concrete implementation declared in the proven final
class, following override symbols rather than method spelling. Effective argument and result types must agree,
and all arguments must already be explicit. Inherited implementations, fake overrides, interface defaults,
generic methods, super calls and canonical Any operations retain their established paths. Override search is
bounded to 256 symbols. Redundant implicit receiver upcasts can disappear; initializers, explicit casts and
argument effects remain. Existing final-class lowering emits the direct call, with the same artifact verification,
prepared calls, exception handling and GC protocol. This pass does not expand reference-method bodies or change
the executable format.

During instruction emission the compiler also tracks fresh allocations, including collection factories,
through checked reference conversions and immutable local copies. A matching concrete type test can
select its successful branch. After normal cast validation, a conversion back to the exact allocation
type can reuse its original register. Interface calls reuse the same override and signature checks as
the IR pass. Mutable bindings, capture cells, parameters and joins without an allocation proof retain
runtime checks and dispatch. The original register is an ordinary live operand across suspension.

### Two-way receiver choices

Before refining aliases, `GuestReceiverChoices` can move a call into both arms of an immutable local
initialized by a two-way choice. Its only use must be the receiver of the entire expression in the next
local initializer, local assignment or return. Each arm must read a value with a proven direct target.
The original condition runs once. Only the selected arm evaluates the arguments and invokes its target.
The pass copies at most 48 nodes per site and only admits simple trees of reads, constants and
non-suspending calls. Missing proofs, multiple uses and exhausted budgets preserve the original call.
The existing receiver pass resolves the two resulting sites before specialization and capture layout.

## Escape analysis and scalar replacement

### Direct helper calls

After receiver refinement, `GuestCallEscape` checks project-level functions with one non-null
reference parameter, up to three primitive parameters and a primitive or Unit result.
The analysis follows direct calls across at most four levels. It excludes generic, suspend,
default-argument and vararg functions. A dependency must be proven before its caller. Cycles,
unresolved forwarding, nested functions and unmatched uses such as a stored reference prevent
the proof.

For an exact `ArrayList` parameter, every access must read the size, get or replace an element,
or forward the same reference to another proven helper. An indexed write may change the contents.
No caller may infer that previously read elements are unchanged. The compilation session records
the stable parameter index by symbol. This lets a loop retain its logical bound across a call even
when the helper is too large to expand. An index copy can stand for the tested index only when
created inside the same iteration, under the existing single-increment proof.

Helpers of at most 48 IR nodes can expose eligible operations to the scalar passes. Collection
helpers must have a single statement. Object helpers can have up to eight statements, including
branches, default primitive field reads and writes, and immutable copies of the parameter. Every
use of a copy must satisfy the same proof, including temporary receivers of compound assignments.
Map lookups require every reaching definition to prove a known hash-map factory. Both helper
expansion and nullable scalar lowering follow up to 64 expressions through aliases and exhaustive selections. Every arm must
agree on the implementation, type arguments and receiver view. This proof grants no list stability.
Expansion uses the common Kotlin inliner in reverse dependency order. Each layer charges the shared
budget for eligible call sites after copying the outer helpers. A call with an unknown receiver keeps
the original helper even if another call to the same function can expand.
The argument temporaries preserve evaluation order. A sole final return can deliver its value
directly. Multiple exits retain their original return targets.

### Local bindings

`GuestLocalAliases` groups immutable local bindings by their original
constructor or compiler-recognized factory call. Each subsequent binding must resolve to a
same-type read in the same function. An initializer can pass this read through up to four
calls to top-level project functions. Each must return its sole non-null parameter unchanged
and have at most eight statements, consisting of optional immutable copies followed by one
return. The proof checks nested arguments and the full body, so it cannot discard effects,
other inputs, alternate results or recursive calls. Every removed call counts against the
shared budget. A returned reference is still subject to the same use checks as a bare copy.

The analysis records the root directly for every link. A copy may feed further eligible copies,
dispatch receivers and proven stable list arguments.
Passing a copy to an unknown target, comparing its identity, returning it, capturing it or assigning it to a mutable variable leaves
the group unchanged. The pass shares the automatic expansion budget and runs before layout.

Folding removes only the copy declarations and redirects their receiver reads to the original
binding. It never moves the initializer. All uses of the root remain visible to the subsequent
proofs, including escapes and mutations. For example, clearing a list through one name prevents
hoisting its size in a loop that reads another name. A map lookup through a copy can use the
factory proof on the root. Replacing an object or specializing a list still requires the separate
checks for those operations.

`GuestScalarReplacement` considers immutable local bindings to primary
constructor calls of final, top-level project classes. The class must have only an Any superclass,
no type parameters or initializer blocks and one to eight non-null constructor properties
with default accessors. Every parameter is supplied explicitly. A property can hold a primitive
or a reference to a final, non-generic project class. A written property requires a default setter.

The analysis checks each use in the declaring function. It accepts default accessors and
parameterless methods returning one expression of at most 48 nodes with scalar constants,
reads of the object's primitive properties and selected primitive arithmetic or bitwise operations.
Synthetic locals evaluate constructor arguments once in call-site order, including unused arguments.
A field that receives a write uses a mutable local shared by all folded aliases. A setter evaluates
its argument before updating that local. Earlier reads retain their values even when a later
operand changes the field.

Replacing a parent exposes its reference fields as ordinary locals. The alias pass runs again
on the new bindings. A shared child keeps a single identity and can itself become scalar locals
only after all its uses pass the same checks. A reassigned reference slot keeps the original
snapshot semantics. The pass stops after four layers or when it exposes no more reference slots.
Every layer uses the same expansion budget.

### Conditional materialization

`GuestConditionalEscape` tracks the arms of a decision in the same statement list as the allocation.
The decision can be a statement, a local initializer or a return value. If only one arm needs the
object's identity and no use follows the decision, the compiler moves the allocation into that arm.
The original arguments still run at the declaration. On branch entry the constructor receives the
current field values, and all uses in that arm share the resulting object. A decision in a loop
cannot move an allocation made outside that loop. Captures, multiple escaping arms and uses after
the join retain the original allocation.

Ordinary local and reference liveness applies across suspension. Checkpoints require no special
representation. Deferring an allocation can change when an out-of-memory failure occurs.

The serialized program determines the accounting. Eliminating a construction removes its heap request,
allocation charge and potential allocation failure. Other instructions and surviving allocations still
use the usual limits. Existing artifacts and their checkpoints retain their original code and identity.

## Reference arrays and register allocation

Concrete `Array<GuestClass>` uses become distinct local nominal array types whose elements are exact Guest class
references. Existing array instructions allocate, load, and store them; the verifier checks element types and GC
follows live references in their slots. Execution tracing consults each frame's safepoint map before resolving a
reference register, so a dead register left after GC cannot invalidate a running program.

### Propagating integer bounds

While visiting reachable functions, the linker runs `IntegerFacts` before marking their blocks and
dependencies. It resolves imports against the original semantic hashes. A separate relocation view
holds rewritten instructions, any new constants, live block counts and debug positions. Dense IDs and
canonical constant ordering are assigned by the existing linker.

Each register carries a closed interval for a signed `Int`, a Boolean fact or a known array length.
Copies preserve these facts. Exact operations use wrapping arithmetic and masked shifts. For uncertain
sums, differences and products, overflow of an endpoint discards the proof. A non-negative bit mask
bounds the result. Signed comparisons can narrow each outgoing edge, including copies of the compared
operands that still hold the same definition. Forward joins take the enclosing interval. A growing
bound on a back edge widens to the corresponding `Int` extreme. Resume edges discard incoming facts.

Only after convergence can the linker replace a proven value with a constant or a branch with a jump.
An exact length requires a successful allocation on every path. Array accesses retain their checked
instructions. Division, remainder, calls and other potentially failing operations stay observable.
Neighboring blocks on a simplified path can share a block if the target has a single predecessor,
the jump has no inline dependents and the combined cost fits both the input slice floor and 64 units.
The merge preserves loop headers, allocation boundaries and source positions. Live inline parents
prevent deletion of their blocks. The normal liveness pass regenerates roots and the linker derives
cost requirements from emitted instructions.

Functions with handlers, more than 8,192 instructions or more than 65,536 register slots across block
entries bypass this analysis. If a block needs more than twelve visits the entire function keeps its
original code. `IntegerFactsTest` covers arithmetic extremes, edge refinement, back edges, suspensions,
debug anchors and budgets. `LibraryModuleLinkerTest` checks block costs with and without folding.

### Reusing checked heap values

After relocation, `HeapValueForwarding` tracks successful field reads, array loads and length
checks. A later read of the same address can use an ordinary `Move` from an available register
with the same semantic type and physical shape. The first access, every store and the original
evaluation of the operands remain in place. The linker resolves imported array layouts before
forwarding a stored value. A narrow or unknown element representation requires a fresh load
because the stored bits may differ from the input register.

The analysis follows register copies and repeated constants that can feed a heap access or another
copy. Arithmetic-only temporaries leave the table available for memory operands. Overwriting a register invalidates
dependent addresses and values. A field write invalidates that field for all receivers, including
possible aliases. Imported fields are treated conservatively. Any array write or copy discards
known elements across all arrays while leaving lengths intact. Calls, allocations, static accesses,
task operations and unknown instructions discard the whole state.

At a join only facts shared by every incoming path survive. Backedge targets, loop headers and
resume blocks start empty. Functions with exception handlers bypass the pass. Each state holds
at most 64 facts and the analysis keeps at most 64 pending block entries. When a new fact
would overflow the table, it evicts the oldest alias first, then a constant, then a checked
address. A full pending table leaves the additional block without incoming facts. `HeapValueForwardingTest` covers the proof and invalidation rules.
The existing register allocator removes coalesced copies and rebuilds liveness and roots.

### Propagating SSA values

After heap forwarding, `SsaValues` versions each register definition and assigns a common
value number to identical typed computations. The key preserves operand order, conversion
modes, target types and immediates. A replacement needs a register that still holds the result
on every incoming path. Overwriting the source of a copy leaves the old definition intact.
A successful division or checked cast can supply a later identical result. The first operation
stays in place, including when its value is unused. Calls, allocations and heap accesses
never supply expression keys.

At a join, each phi uses the original register. Equal incoming numbers survive a forward
join. Loop headers, backward edges and suspension continuations start with fresh numbers.
A worklist follows all incoming definitions, including deferred backedges, before discarding
unused copies, constants and nulls. Inline debug anchors stay in place. The linker relocates
source positions before register allocation. The SSA graph lives only during compilation.

The pass skips functions with exception handlers, more than 8,192 instructions or more than
65,536 register slots across block entries. `SsaValuesTest` covers reuse and invalidation.

### Register allocation

After reachability pruning and relocation, the linker reuses temporary registers whose lifetimes do not overlap.
Allocation uses the same control-flow analysis as GC roots, including loop back edges, exceptional edges and resume
blocks. The analysis indexes instruction nodes and read/write sets once per function, propagates liveness
with request-local bitsets, and materializes register sets only for the final boundaries. An exception destination
is killed only on its exceptional edge; normal continuations and other handlers retain their own live inputs.
Only identical semantic types and physical shapes share a register; parameters, caught-exception destinations
and operands in unreachable code retain dedicated slots. Inputs and destinations remain distinct through an instruction,
including allocation and suspended calls. A `Move` whose source dies at that instruction may share its destination
when no other boundary makes the pair interfere. A coalesced self-copy is removed; an instruction anchoring an inline
debug parent remains present. Collapsed debug boundaries retain the last source entry and relocate dense inline-parent
IDs. Other instructions retain their order. Root maps, metered block costs, linked module hashes and frame storage
requirements are rebuilt through the existing allocation, linking and writing stages. The artifact encoding and runtime
layout/verifier contract are unchanged; already compiled artifacts retain their original frame storage.

`ServerCompilerService` performs bounded asynchronous preparation, persistent-cache lookup, and single-flight
deduplication by compilation identity. Minecraft-facing code submits requests and drains completions; worker and cache
I/O run outside the server tick thread.

## Enum identity storage

The generated Kotlin runtime module owns a non-generic abstract `kotlin.Enum` class with name/ordinal
fields. Guest source `Enum<E>` and `Enum<*>` map to this base, while each concrete enum retains its own
nominal type and singleton fields. Initializers create entry objects, set exact declaration names and
indices, then publish static references. Trusted getters emit ordinary base field reads, including for
separately compiled enums. This introduces no host lookup, per-enum dispatch table or VM instruction.
