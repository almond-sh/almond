import React from 'react';
import clsx from 'clsx';
import Link from '@docusaurus/Link';
import useBaseUrl from '@docusaurus/useBaseUrl';
import useDocusaurusContext from '@docusaurus/useDocusaurusContext';
import {useColorMode} from '@docusaurus/theme-common';
import Layout from '@theme/Layout';

import styles from './index.module.css';

// The videos are recorded by demos/record.sh, from the demos/*.sc scripts
const features = [
  {
    title: (
      <>
        All the <a href="https://ammonite.io">Ammonite</a> niceties
      </>
    ),
    video: 'frontpage/ammonite',
    imageAlt: 'Ammonite features',
    content: (
      <>
        <p>
          Ammonite is a modern and user-friendly Scala shell. Almond wraps it in a Jupyter kernel,
          giving you all its features and niceties, including customizable pretty-printing,{' '}
          <Link to="/docs/usage-directives">using directives</Link>, advanced dependency handling,
          and its <Link to="/docs/api-ammonite">API</Link>, right from Jupyter.
        </p>
        <p>
          This also makes it easy to copy code from{' '}
          <Link to="/docs/usage-notebooks">notebooks</Link> to Ammonite scripts, and vice versa.
        </p>
      </>
    ),
  },
  {
    title: 'APIs to interact with Jupyter front-ends',
    video: 'frontpage/progressbar',
    imageAlt: 'Progress bar',
    content: (
      <p>
        Almond exposes <Link to="/docs/api-jupyter">APIs</Link> to interact with Jupyter
        front-ends. Call them from notebooks… or from your own{' '}
        <Link to="/docs/dev-libraries">libraries</Link>.
      </p>
    ),
  },
  {
    title: 'Interactive widgets',
    video: 'frontpage/widgets',
    imageAlt: 'Widgets',
    content: (
      <p>
        Add sliders, buttons, text fields, and all the other{' '}
        <a href="https://ipywidgets.readthedocs.io">Jupyter widgets</a> to your notebooks with{' '}
        <Link to="/docs/usage-widgets">almond-widgets</Link>. Their values are kept in sync with
        the kernel, and your code can react to users interacting with them.
      </p>
    ),
  },
  {
    title: 'Debugger',
    video: 'frontpage/debugger',
    imageAlt: 'Debugger',
    // the recording shows the notebook along with the debugger sidebar, give it more room
    wide: true,
    content: (
      <p>
        Debug the code of your cells with the{' '}
        <a href="https://jupyterlab.readthedocs.io/en/latest/user/debugger.html">JupyterLab debugger</a>:
        set breakpoints, step through code, and look at the call stack and at the values of
        variables (<Link to="/docs/usage-debugger">experimental</Link>).
      </p>
    ),
  },
  {
    title: 'Plotting libraries',
    video: 'frontpage/plotly',
    imageAlt: '3D surface plot',
    content: (
      <p>
        <Link to="/docs/usage-plotting">Plot things from notebooks</Link> with{' '}
        <a href="https://github.com/alexarchambault/plotly-scala">plotly-scala</a>,
        Vega and Vega-Lite, or any library rendering images or HTML. Plots can be interactive,
        like this 3D surface, computed in Scala, that you can rotate, zoom, and hover.
      </p>
    ),
  },
  {
    title: 'Python cells',
    video: 'frontpage/python',
    imageAlt: 'Matplotlib plot from a Python cell',
    content: (
      <p>
        Run Python code in <code>%%python</code> cells, with{' '}
        <Link to="/docs/usage-python"><code>//&gt; using python</code></Link>. Python and Scala
        share values, and libraries like{' '}
        <a href="https://matplotlib.org">Matplotlib</a> display their plots in the notebook.
      </p>
    ),
  },
  {
    title: 'Spark support',
    video: 'frontpage/spark',
    imageAlt: 'Spark',
    content: (
      <p>
        Load the <Link to="/docs/usage-spark">Spark</Link> version of your choice, create a Spark
        session, and start using it from your notebooks.
      </p>
    ),
  },
  {
    title: 'Custom kernels',
    video: 'frontpage/echo',
    imageAlt: 'Echo kernel',
    content: (
      <p>
        <Link to="/docs/dev-custom-kernel">Write Jupyter kernels</Link> for the language of your
        choice, in Scala, by relying on the exact same libraries as Almond.
      </p>
    ),
  },
];

function HomeSplash() {
  const {siteConfig} = useDocusaurusContext();
  return (
    <header className={styles.splash}>
      <div className="container">
        <img
          className={styles.logo}
          src={useBaseUrl('logos/impure-logos-almond-0.svg')}
          alt="Almond logo"
        />
        <h1 className={styles.title}>{siteConfig.title}</h1>
        <p className={styles.tagline}>{siteConfig.tagline}</p>
        <div className={styles.buttons}>
          <Link
            className="button button--primary button--lg"
            href="https://mybinder.org/v2/gh/almond-sh/examples/main?urlpath=lab%2Ftree%2Findex.ipynb">
            Try it online
          </Link>
          <Link className="button button--primary button--lg" to="/docs/try-docker">
            Try it with docker
          </Link>
          <Link className="button button--primary button--lg" to="/docs/quick-start-install">
            Install
          </Link>
        </div>
      </div>
    </header>
  );
}

// Videos recorded by demos/record.mjs, with a poster image (the last frame of the video), shown
// while the video loads, or instead of it when it can't be played. Videos are recorded with the
// light and dark themes of JupyterLab, the one matching the color mode of the website is shown.
function FeatureVideo({video: name, alt}) {
  const {colorMode} = useColorMode();
  const video = colorMode === 'dark' ? `${name}-dark` : name;
  return (
    <video
      // changing the sources of a video element doesn't reload it, re-create it instead
      key={video}
      className={styles.featureImage}
      autoPlay
      loop
      muted
      playsInline
      poster={useBaseUrl(`${video}.png`)}
      aria-label={alt}>
      <source src={useBaseUrl(`${video}.webm`)} type="video/webm" />
      <source src={useBaseUrl(`${video}.mp4`)} type="video/mp4" />
    </video>
  );
}

function Feature({title, image, video, imageAlt, content, imageLeft, wide}) {
  return (
    <section className={styles.feature}>
      <div className="container">
        <div className={clsx('row', styles.featureRow, imageLeft && styles.featureRowReverse)}>
          <div className={clsx('col', wide ? 'col--4' : 'col--6')}>
            <h2>{title}</h2>
            {content}
          </div>
          <div className={clsx('col', wide ? 'col--8' : 'col--6')}>
            {video ? (
              <FeatureVideo video={video} alt={imageAlt} />
            ) : (
              <img className={styles.featureImage} src={useBaseUrl(image)} alt={imageAlt} />
            )}
          </div>
        </div>
      </div>
    </section>
  );
}

export default function Home() {
  const {siteConfig} = useDocusaurusContext();
  return (
    <Layout description={siteConfig.tagline}>
      <HomeSplash />
      <main>
        {features.map((feature, idx) => (
          <Feature key={idx} imageLeft={idx % 2 === 1} {...feature} />
        ))}
      </main>
    </Layout>
  );
}
