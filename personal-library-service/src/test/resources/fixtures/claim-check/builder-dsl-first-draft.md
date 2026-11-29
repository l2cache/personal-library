The passages never define "type-safe builder" as a term. They do show the mechanism behind the builder-style DSLs they describe, so I can only answer the second half, and only through those examples.

**What the passages show about builder-style DSLs**

- The build { ... } example is a builder-style DSL. Properties such as version, src and test, and functions such as dependency() and task(), are used inside a lambda without being defined next to it, so they must come from an implicit context [P4].
- The syntax build {...} is shorthand for calling build({...}), a function that takes a lambda as its last parameter [P4].

**How lambdas with receivers make it work**

- Declaring the parameter as Config.() -> Unit treats the lambda as if it were an extension function of Config [P4].
- The lambda can then be invoked in the context of an implicit receiver of type Config, and inside it this refers to that Config instance [P4].
- Because of this, version = "1.2" reads as this.version = "1.2" [P4].
- build() creates a Config instance, runs the lambda with it as the receiver, and prints the result. This can be shortened to Config().apply(block) [P4].
- A nested lambda gets its own receiver. The lambda passed to task() has CommandContext as its receiver [P1].
- Splitting contexts across receivers makes invalid call sequences compile errors instead of silent misbehaviour. The register example shows this [P3].
- Inner classes such as Starts and Ends let a new context still reach the state of the outer Meeting instance [P5].

**Limits of the receiver mechanism**

- By default, nested lambdas have several implicit receivers. A call to dependency() inside the task() lambda therefore compiled, because Kotlin fell back to the outer Config receiver [P1].
- Marking the receiver classes with an annotation that is itself marked @DslMarker restricts lookup to a single implicit receiver. The same call then fails to compile [P1].
- DslMarker does not stop functions from the surrounding lexical scope, such as println(), from being called inside the lambda [P1].
