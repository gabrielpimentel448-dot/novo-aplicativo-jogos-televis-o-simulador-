import React from 'react';

export default function App() {
  return (
    <main style={{ width: '100vw', height: '100vh', margin: 0, padding: 0, overflow: 'hidden', background: '#050814' }}>
      <iframe
        src="/ps5-philco40-tv-standalone.html"
        title="PS5 Philco 40 TV GameHub v4.0"
        style={{ width: '100%', height: '100%', border: 'none', display: 'block' }}
        allow="gamepad; autoplay; fullscreen; clipboard-read; clipboard-write"
      />
    </main>
  );
}
