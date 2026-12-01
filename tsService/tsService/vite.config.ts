import react, { reactCompilerPreset } from '@vitejs/plugin-react'
import babel from '@rolldown/plugin-babel'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig({
  devtools: {
    // Remove this `apply` property to enable devtools for build as well
    apply: 'serve',
  },
  server: {
    proxy: {
      // Whisper first: Vite matches proxy keys in declaration order.
      '/api/whisper': {
        target: 'http://localhost:8101',
        changeOrigin: true,
        rewrite: (p) => p.replace(/^\/api\/whisper/, ''),
      },
      '/api': {
        target: 'http://localhost:8090',
        changeOrigin: true,
      },
    },
  },
  plugins: [
    react(),
    babel({ presets: [reactCompilerPreset()] })
  ],
})
