# RadRower web dashboard

Static PWA for connecting to a ProForm Sport RL rower with Web Bluetooth.

- Serve this directory over HTTPS or `localhost`; opening `index.html` with `file://` does not work.
  From the repository root, then open <http://localhost:8080>:

  ```sh
  busybox httpd -f -p 127.0.0.1:8080 -h web
  ```

- Use a Web Bluetooth-capable browser (typically Chrome or Edge); turn on the rower before connecting.
- Workouts are stored in the browser. Google Health and Intervals.icu exports are optional.
- Run the JavaScript tests from the repository root with Node.js 22.7 or newer:

  ```sh
  node --experimental-default-type=module --test web/*.test.js
  ```

