import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import '@fontsource/gothic-a1/400.css'
import '@fontsource/gothic-a1/700.css'
import '@fontsource/nanum-gothic-coding/400.css'
import '@fontsource/nanum-gothic-coding/700.css'
import '@astryxdesign/core/reset.css'
import '@astryxdesign/core/astryx.css'
import './querysentinel.css'
import './index.css'
import './charts.css'
import './overview.css'
import './cabinet/cabinet.css'
import App from './App.jsx'
import Providers from './Providers.jsx'

const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })

createRoot(document.getElementById('root')).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <Providers>
          <App />
        </Providers>
      </BrowserRouter>
    </QueryClientProvider>
  </StrictMode>,
)
