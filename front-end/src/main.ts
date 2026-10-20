import { createApp } from 'vue';
import App from './App.vue';
import router from './router';
import './styles.css';
import './styles-light.css';

createApp(App).use(router).mount('#root');
