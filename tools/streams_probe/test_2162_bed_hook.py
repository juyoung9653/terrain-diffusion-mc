"""Static, fail-closed audit for the Streams 2.16.2 shallow-bed hook.

This only reads the distributed Streams bytecode and TD mixin source.  It never
starts Minecraft or generates chunks.
"""
if __package__:
    from .shallow_bed_audit import audit
else:
    from shallow_bed_audit import audit


def main() -> None:
    jar = audit("2.16.2", "dev.streamsreflowing.worldgen.NoDecompilePermissionEver_001")
    print("StreamsShallowBed2162HookTest: PASS", jar.name)


if __name__ == "__main__":
    main()
