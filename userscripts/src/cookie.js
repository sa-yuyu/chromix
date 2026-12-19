// Android Cookie transport. Scope, HttpOnly permission and CDP remain native-owned.
(S) => {
  'use strict';
  const { Object, JSON, Promise, Error, TypeError } = S;
  const methods = { __proto__: null, CookieList: 'list', CookieSet: 'set', CookieDelete: 'delete' };
  return function cookieBridge(backend) {
    function send(command, options, done) {
      try {
        const details = Object.assign(Object.create(null), options);
        // The authenticated request closure supplies identity; never trust script input.
        delete details.scriptId;
        backend.request('cookie', { __proto__: null, method: methods[command],
          details: JSON.parse(JSON.stringify(details)) }, done);
      } catch (error) { done({ __proto__: null, error: error.message || S.String(error) }); }
    }
    function call(command, options, callback) {
      send(command, options, reply => {
        backend.invoke(callback, S.publicData(reply.result), reply.error);
      });
    }
    return { __proto__: null,
      call,
      post(command, options) {
        send(command, options, reply => { if (reply.error) backend.fail(reply.error); });
      },
      promise(command, options) {
        return new Promise((resolve, reject) => send(command, options, reply => {
          if (reply.error) reject(reply.errorType === 'TypeError' ? new TypeError(reply.error) : new Error(reply.error));
          else resolve(command === 'CookieList' ? S.publicData(reply.result) : null);
        }));
      },
    };
  };
}
