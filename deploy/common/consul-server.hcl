# One distinct copy per physical host. Replace all placeholders.
datacenter = "inverseek-lab"
node_name = "REPLACE_WITH_UNIQUE_HOST_NAME"
data_dir = "REPLACE_WITH_ABSOLUTE_DATA_DIRECTORY"
bind_addr = "REPLACE_WITH_THIS_HOST_IP"
advertise_addr = "REPLACE_WITH_THIS_HOST_IP"
client_addr = "127.0.0.1"
server = true
bootstrap_expect = 3
retry_join = ["REPLACE_WITH_H1_IP", "REPLACE_WITH_H2_IP", "REPLACE_WITH_H3_IP"]
ports {
  dns = -1
  grpc = -1
  grpc_tls = -1
}
ui_config {
  enabled = false
}
