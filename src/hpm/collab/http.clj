(ns hpm.collab.http
  "Plain HTTP endpoints for collaboration. Hyper only announces `{epoch version}`;
  editors pull and push over these, so step delivery never depends on rendering.

    GET  /collab/:id               {epoch schema-version version doc log-base}
    GET  /collab/:id/steps?since=v {epoch from to steps client-ids [gap]}
    POST /collab/:id/steps         authority outcome for the request body

  Each response is read from one authority state, so it is atomic. POSTs are
  idempotent by request-id (the authority remembers outcomes), so the client may
  retry after a lost response. The user is taken from the server (`:user`),
  never from the request body."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [hpm.collab.authority :as a]
            [hpm.collab.cursors :as cursors])
  (:import (java.io InputStream)
           (java.net URI)))

(def default-max-body
  "Bytes. Generous for typing batches; the authority bounds steps and doc size."
  (* 2 1024 1024))

(defn- respond [status body]
  {:status status
   :headers {"Content-Type" "application/json" "Cache-Control" "no-store"}
   :body (json/generate-string body)})

(defn- error [status msg] (respond status {:error msg}))

(defn- read-limited
  "The request body as a string, or ::too-large beyond `limit` bytes."
  [^InputStream in limit]
  (if-not in
    ""
    (let [bytes (.readNBytes in (int (inc limit)))]
      (if (> (alength bytes) limit) ::too-large (String. bytes "UTF-8")))))

(defn- header [req k] (get-in req [:headers k]))

(defn- same-origin?
  "Refuse browser posts from another origin. Requests without an Origin header
  (non-browser clients, tests) are allowed."
  [req]
  (if-let [origin (header req "origin")]
    (try (= (.getAuthority (URI. origin)) (header req "host"))
         (catch Exception _ false))
    true))

(defn- parse-since [s]
  (when (and (string? s) (re-matches #"\d{1,18}" s)) (parse-long s)))

(defn- steps-response [doc since {:keys [head changes]}]
  (let [{:keys [epoch]} (head doc)
        r (changes doc since)]
    (respond 200 (cond-> (assoc r :epoch epoch) (:gap r) (update :gap name)))))

(defn- submit-response [doc req {:keys [user max-body cursor-store submit]}]
  (let [ctype (or (header req "content-type") "")]
    (cond
      (not (same-origin? req)) (error 403 "Cross-origin request")
      (not (str/starts-with? ctype "application/json")) (error 415 "Expected application/json")
      :else
      (let [body (read-limited (:body req) max-body)]
        (if (= ::too-large body)
          (error 413 "Request body too large")
          (let [parsed (try (json/parse-string body true) (catch Exception _ ::bad))]
            (if-not (map? parsed)
              (error 400 "Expected a JSON object")
              (respond 200 (if cursor-store
                             (cursors/update! cursor-store (user req) parsed)
                             (submit doc (assoc parsed :user (user req))))))))))))

(defn wrap-collab
  "Ring middleware serving the collaboration endpoints under `prefix` (default
  \"/collab\"). Options: :document (fn [id] authority-atom-or-nil),
  :user (fn [req] user), :max-body bytes."
  [handler {:keys [document prefix] :or {prefix "/collab"} :as opts}]
  (let [opts (merge {:max-body default-max-body :user (constantly nil)
                     :snapshot a/snapshot :head a/head :changes a/steps-since :submit a/submit!
                     :changes-path "steps"} opts)
        path (str "/" (:changes-path opts))
        pattern (re-pattern (str "^" (java.util.regex.Pattern/quote prefix) "/([A-Za-z0-9_-]+)("
                                 (java.util.regex.Pattern/quote path) "|/cursors)?$"))]
    (fn [req]
      (if-let [[_ id steps?] (re-matches pattern (or (:uri req) ""))]
        (if-let [doc (document id)]
          (cond
            (= [:get nil] [(:request-method req) steps?]) (respond 200 ((:snapshot opts) doc))
            (= [:get path] [(:request-method req) steps?]) (if-let [since (parse-since (get-in req [:query-params "since"]))]
                          (steps-response doc since opts)
                          (error 400 "since must be a non-negative integer"))
            (= [:post path] [(:request-method req) steps?]) (submit-response doc req opts)
            (= [:post "/cursors"] [(:request-method req) steps?]) (if-let [store (when-let [lookup (:cursors opts)] (lookup id))]
                                   (submit-response doc req (assoc opts :cursor-store store :max-body 4096))
                                   (error 404 "Cursors unavailable"))
            :else (error 405 "Method not allowed"))
          (error 404 "Unknown document"))
        (handler req)))))
