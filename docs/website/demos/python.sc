// Front page demo: "Python cells"
// Each "// %%" line starts a cell, typed then run by record.mjs (see README.md).
// Python cells run in the kernel, via ScalaPy, with the Python of the environment JupyterLab runs
// from (that needs matplotlib and numpy). Scala values are passed to them with -i.

// %demo height=760

// %%
//> using python

// %%
val freqs = Seq(1.0, 2.0, 3.0)

// %% pause=3500
%%python -i freqs
import numpy as np
import matplotlib.pyplot as plt

x = np.linspace(0, 2 * np.pi, 200)
plt.figure(figsize=(6, 2.6))
for f in freqs:
    plt.plot(x, np.sin(f * x), label=f"sin({f:g}x)")
plt.legend(loc="upper right");
