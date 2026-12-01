"""Run the geology-v2 checks through the shared geology launcher."""
if __package__:
    from .test_geology import run_check
else:
    from test_geology import run_check


if __name__ == "__main__":
    run_check("geology-v2")
