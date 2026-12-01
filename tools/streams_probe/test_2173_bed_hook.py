"""Fail-closed static audit for the Streams 2.17.3 shallow-bed hook.

This reads distributed bytecode and the TD mixin source only. It verifies every
known call site of the 2.17.3 native depth helper, so a renamed or duplicated
carver route cannot silently bypass the one-block-bed correction.
"""
if __package__:
    from .shallow_bed_audit import audit
else:
    from shallow_bed_audit import audit


def main() -> None:
    jar = audit("2.17.3", "dev.streamsreflowing.worldgen.SourceGivenToAuthorizedOnly_001",
                "dev.streamsreflowing.worldgen.LicensedCodeNotForAnalysis_004")
    print("StreamsShallowBed2173HookTest: PASS", jar.name,
          "depthCallsites=4 (carver=3, braidDiagnostic=1)")


if __name__ == "__main__":
    main()
