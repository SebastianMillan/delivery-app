import type { CapacitorConfig } from '@capacitor/cli';

const config: CapacitorConfig = {
  appId: 'com.deliverysl.luxurydelivery.rider',
  appName: 'Luxury Delivery Rider',
  webDir: 'dist/luxurydelivery-rider-app/browser',
  backgroundColor: '#080e1a',
  plugins: {
    SystemBars: { style: 'DARK', initialViewportFitValueHint: 'cover' },
  },
};

export default config;
