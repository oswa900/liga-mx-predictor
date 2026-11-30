'use strict';

// Se carga antes que la página para que no parpadee en modo claro.
try {
  if (localStorage.getItem('theme') === 'dark') document.documentElement.dataset.theme = 'dark';
} catch (e) {
  // Sin acceso al almacenamiento se usa el modo claro.
}
