import type { CapacitorConfig } from '@capacitor/cli';

const config: CapacitorConfig = {
  appId: 'com.deliverysl.luxurydelivery.customer',
  appName: 'Luxury Delivery',
  webDir: 'dist/luxurydelivery-customer-app/browser',
  backgroundColor: '#080e1a',
  plugins: {
    SystemBars: { style: 'DARK', initialViewportFitValueHint: 'cover' },
  },
};

export default config;
