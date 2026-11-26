(ns hpm.uploads
  "Small, disk-backed uploads for the demos. Files and document state are separate."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io])
  (:import [java.nio.file Files StandardCopyOption]
           [java.util UUID]))

(def max-bytes (* 10 1024 1024))
(def directory "data/uploads")

(defn- response [status data]
  {:status status :headers {"Content-Type" "application/json"}
   :body (json/generate-string data)})

(defn- image-extension [bytes]
  ;; Only these raster formats are served inline. In particular, HTML and SVG
  ;; uploads never run on the application's origin.
  (let [b (mapv #(bit-and 255 %) (take 12 bytes))]
    (cond
      (= (take 8 b) [137 80 78 71 13 10 26 10]) ".png"
      (= (take 3 b) [255 216 255]) ".jpg"
      (#{"GIF87a" "GIF89a"} (String. bytes 0 (min 6 (alength bytes)) "US-ASCII")) ".gif"
      (and (= (take 4 b) [82 73 70 70]) (= (drop 8 b) [87 69 66 80])) ".webp"
      :else ".bin")))

(def image-types {".png" "image/png" ".jpg" "image/jpeg" ".gif" "image/gif" ".webp" "image/webp"})

(defn- upload! [request dir]
  (if-not (= "1" (get-in request [:headers "x-file-upload"]))
    (response 403 {:error "Upload header required"})
    (with-open [in (or (:body request) (java.io.ByteArrayInputStream. (byte-array 0)))]
      (let [bytes (.readNBytes ^java.io.InputStream in (inc max-bytes))]
        (cond
          (> (alength bytes) max-bytes) (response 413 {:error "Maximum file size is 10 MiB"})
          (zero? (alength bytes)) (response 400 {:error "Empty file"})
          :else
          (let [extension (image-extension bytes)
                id (str (UUID/randomUUID) extension)
                _ (.mkdirs (io/file dir))
                target (io/file dir id)
                temp (Files/createTempFile (.toPath (io/file dir)) "upload-" ".tmp"
                                           (make-array java.nio.file.attribute.FileAttribute 0))]
            (try
              (Files/write temp bytes (make-array java.nio.file.OpenOption 0))
              (Files/move temp (.toPath target)
                          (into-array java.nio.file.CopyOption [StandardCopyOption/ATOMIC_MOVE]))
              (response 201 {:url (str "/uploads/" id) :image (contains? image-types extension)})
              (finally (Files/deleteIfExists temp)))))))))

(defn wrap-uploads
  ([handler] (wrap-uploads handler directory))
  ([handler dir]
   (fn [{:keys [uri request-method] :as request}]
     (cond
       (and (= uri "/uploads") (= request-method :post)) (upload! request dir)
       (and (.startsWith ^String uri "/uploads/") (#{:get :head} request-method))
       (if-let [[_ id extension] (re-matches #"/uploads/([0-9a-f-]{36}(\.(?:png|jpg|gif|webp|bin)))" uri)]
         (let [file (io/file dir id)
               image-type (image-types extension)]
           (if (.isFile file)
             {:status 200
              :headers {"Content-Type" (or image-type "application/octet-stream")
                        "Content-Length" (str (.length file))
                        "X-Content-Type-Options" "nosniff"
                        "Content-Security-Policy" "default-src 'none'; sandbox"
                        "Content-Disposition" (str (if image-type "inline" "attachment")
                                                   "; filename=\"" id "\"")}
              :body (when (= request-method :get) file)}
             (response 404 {:error "File not found"})))
         (response 404 {:error "File not found"}))
       :else (handler request)))))
